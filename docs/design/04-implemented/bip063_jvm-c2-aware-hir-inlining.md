# BIP063: JVM C2-Aware HIR Inlining Cost Model

|                   |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                     |
|-------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**           | 063                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                 |
| **Date**          | 2026-12-07                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                          |
| **Status**        | Implemented (`BIP063-D1`–`BIP063-D6` settled; `BIP063-I1`–`BIP063-I2` implemented)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  |
| **Depends on**    | WebAssembly 3.0 & `CompilationTarget` ([bip025_compile-to-wasm.md](bip025_compile-to-wasm.md)), `literally` optimization guard ([bip048_literally-optimization-guard.md](bip048_literally-optimization-guard.md)), profile-guided SROA, cross-module inlining & JVM codegen ([bip061_profile-guided-sroa-inlining-and-jvm-codegen.md](bip061_profile-guided-sroa-inlining-and-jvm-codegen.md)), Zstandard-driven HIR & JVM optimizations ([bip064_zstd-profile-guided-hir-and-jvm-optimizations.md](bip064_zstd-profile-guided-hir-and-jvm-optimizations.md)), and idiomatic JVM bytecode & synthetic wrapper elimination ([bip065_idiomatic-jvm-codegen-and-synthetic-cleanup.md](bip065_idiomatic-jvm-codegen-and-synthetic-cleanup.md))                                                                          |
| **Amends**        | Compiler optimization passes ([bip014_optimization-passes.md](../06-archived/bip014_optimization-passes.md)), unified `HIR` pipeline ([bip039_mir-deorbitation.md](../06-archived/bip039_mir-deorbitation.md)), and profile-guided SROA & JVM codegen ([bip061_profile-guided-sroa-inlining-and-jvm-codegen.md](bip061_profile-guided-sroa-inlining-and-jvm-codegen.md))                                                                                                                                                                                                                                                                                                                                                                                                                                            |
| **Scope**         | Target-aware JVM bytecode cost model for `InlinePass` (`CompilationTarget.JVM` only) that delegates "last-mile" profile-guided inlining to HotSpot C2: calibrated `JvmBytecodeEstimator` in `org.babblelang.opt.hir`, post-simplification `effectiveDelta` with non-escaping SROA `RecordNew`, branch-folding `Const`-argument, and `borrow`-lambda synergy credits, a `300 B` (`-Dbabble.jvmInlineBytes=300`) `FreqInlineSize` cliff guard on callable owners (`HirFunction`s and constructors/class bodies) vs. a `4,000 B` OSR-safe `HugeMethodLimit` ceiling on one-shot initializers, priority-ranked pre-scan call-site selection (`synergy > inner loops > top-level`) with unconditional `Throw`-branch cold-call suppression, and zero IR or behavioral change on WebAssembly 3.0 (`WASM_JS`, `WASM_BARE`) |
| **Compatibility** | 100% semantics-preserving internal optimizer refinement on `CompilationTarget.JVM`; byte-identical execution results across `Interpreter`, JVM `-O0`/`-O1`/`-O2`, `babblebabble`, and WebAssembly 3.0. Adds optional tuning property `-Dbabble.jvmInlineBytes=<n>` (`300` default; `< 0` disables the JVM caller-byte cap for A/B benchmarking) alongside existing `-Dbabble.inlineNodes=<n>`.                                                                                                                                                                                                                                                                                                                                                                                                                      |

---

## 1. Motivation & Problem Statement

### 1.1 The Missing Caller Dimension in `InlinePass`

Today, [`InlinePass.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/InlinePass.java) makes every inlining decision using only two target-blind bounds:

1. **Callee node cap:** `MAX_INLINE_NODES = 35` HIR nodes per candidate callee (`-Dbabble.inlineNodes=35`).
2. **Per-round call-count cap:** `MAX_INLINES_PER_OWNER = 32` inlined call sites per owner per [`PassManager.java`](../../../babble-core/src/main/java/org/babblelang/opt/PassManager.java) round (up to `MAX_ITERATIONS = 3` fixed-point rounds).

`InlinePass` never inspects the **encompassing caller's size**, never distinguishes **bytecode-shrinking wrappers** from **+100-byte helpers**, never distinguishes **hot inner loops** from **unconditionally-throwing cold error branches**, and applies the exact same eagerness on `CompilationTarget.JVM` (backed by HotSpot C2's dynamic profile-guided JIT) as on `WASM_JS`/`WASM_BARE` (where no HotSpot C2 MDO profiler exists).

### 1.2 Why Over-Eager Static HIR Inlining Hurts on HotSpot C2

On OpenJDK HotSpot (`x86_64` and `aarch64`), C2's inliner enforces hard bytecode-size thresholds on every compiled method:

|               HotSpot C2 flag                |  Default |                                                                C2 behavior                                                                 |
|----------------------------------------------|---------:|--------------------------------------------------------------------------------------------------------------------------------------------|
| `MaxTrivialSize`                             |    `6 B` | Always inlined regardless of call frequency or inline depth.                                                                               |
| `MaxInlineSize`                              |   `35 B` | Maximum bytecode size of an unprofiled or cold callee inlined statically by C2.                                                            |
| `FreqInlineSize`                             |  `325 B` | **Hard hot-callee cliff:** if a hot callee's bytecode exceeds `325 B` (`326 B`+), C2 aborts with `failed to inline: hot method too big`.   |
| `InlineSmallCode`                            | `2500 B` | If a callee was already C2-compiled into `> 2,500 B` of native code (`2,000 B` on some targets), C2 refuses to inline it into new callers. |
| `DontCompileHugeMethods` / `HugeMethodLimit` | `8000 B` | If a method exceeds `8,000 B` of JVM bytecode, HotSpot **refuses to JIT-compile it at all** (permanent interpreter execution).             |

After [BIP061](bip061_profile-guided-sroa-inlining-and-jvm-codegen.md) (`BIP061-I1`–`BIP061-I7`) gave all nominal Babble functions and compiled methods binder-free `$spec` entry points (`invokestatic` / `invokevirtual` with unboxed primitives and nominal reference descriptors), leaving a medium-sized helper as a `$spec` call on the JVM is cheap—and gives HotSpot C2 **live MethodData (`MDO`) call-site execution counters and receiver type profiles** that `InlinePass` cannot see at compile time:

1. **Crossing the `325 B` `FreqInlineSize` cliff breaks caller inlineability:**
   Even after `BIP061` cut codegen bloat by 40%–60%, methods such as `SdfBoxFrame.m$distance$u0$spec` (`362 B`, just `37 B` above `325 B` in `BIP061` §6.1), `RotateY.m$hit$spec` (`422 B`), `Sphere.m$hit$spec` (`430 B`), and `Quad.m$hit$spec` (`476 B`) in [`examples/raytracer`](../../../examples/raytracer/README.md) remain above `325 B` in part because `InlinePass` greedily inlines every `<= 35`-node helper (such as escaping `HitRecord.create`) without accounting for the caller's `325 B` budget. Once `F` crosses `325 B`, C2 refuses to inline `F` into *its* hot callers.
2. **Cold-path pollution in codecs and state machines (`babble-zstd`):**
   In [`babble-zstd`](../../../babble-zstd/) ([BIP060](bip060_babble-zstd.md), e.g., [`seq.ba`](../../../babble-zstd/src/main/babble/zstd/seq.ba), [`fse.ba`](../../../babble-zstd/src/main/babble/zstd/fse.ba), [`huff.ba`](../../../babble-zstd/src/main/babble/zstd/huff.ba), [`lz77.ba`](../../../babble-zstd/src/main/babble/zstd/lz77.ba)), functions frequently guard hot inner loops with upfront validation checks (`if bad then throw makeError(...)`), one-shot header setup helpers (`resolveSeqTable`, `validateSlice`), and rare fallback helpers (`copyBytes`, `RingWindow.getBack`). Under lexical top-to-bottom HIR inlining:
   - Early cold helpers consume the caller's `< 325 B` headroom before `InlinePass` even reaches the hot `while` loop; and
   - Inlining cold fallback/error helpers into large hot loops inflates method bytecode and C2 Ideal IR node counts (`LiveNodeCountInliningCutoff`), increasing register pressure and icache footprint on paths that execute 0% of the time in steady state—paths C2's MDO profiler naturally leaves out-of-line.

### 1.3 Division of Labor Between HIR `InlinePass` and HotSpot C2

We do **not** want to disable HIR inlining above `325 B` indiscriminately, because certain HIR inlines unlock downstream Nanopasses that HotSpot C2 **cannot** reliably replicate across a `$spec` call boundary:

| Category of inline candidate                                                                                                                                                       | Who decides best on JVM?                                       | Why                                                                                                                                                                                                                                                                                           |
|:-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|:---------------------------------------------------------------|:----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **1. Shrinking & trivial wrappers** (`netDelta <= 6 B`: `common.u8`, `common.low32`, `inc`, `ByteBuf.size`/`get`, `math.min`/`max`)                                                | **HIR `InlinePass`**                                           | A `$spec` call site emits `11–23 B` of dispatch setup (`callee` + `checkcast` + `UNBOUND`/`rt` + `invoke*`), so inlining a 1–4 node body **shrinks** caller bytecode (`netDelta <= 0`) while unlocking local constant folding, `IntBounds` (`BIP047`), and `HirAeGraphPass` (`BIP057`).       |
| **2. `borrow`-lambda `FunctionRef` devirtualization** (`apply(xs, fn (x) -> ...)`)                                                                                                 | **HIR `InlinePass`**                                           | Rewrites `DynamicCall` through `CompiledFunction` into `DirectBabbleCall` and eliminates closure allocation (`BIP014-I2`); C2 frequently fails to devirtualize through Babble's dynamic callable protocol.                                                                                    |
| **3. Non-escaping `fastRecord` `RecordNew` producers** (`Vec3.plus`/`minus`/`times`, `Ray.at`, `AABB.intersect`)                                                                   | **HIR `InlinePass` + `ScalarReplacePass`**                     | `ScalarReplacePass` (`O9`) runs immediately after `InlinePass` and eliminates the `RecordNew` heap allocation across branches and loop phis—where C2's control-flow-sensitive Escape Analysis routinely bails out.                                                                            |
| **4. Branch-folding `Const`-argument calls** (`helper(x, true)` where the constant resolves an `if`/`match` in the callee)                                                         | **HIR `InlinePass` + `HirEGraphSimplifyPass` / `HirSccpPass`** | Statically prunes dead arms before bytecode emission; C2 only sees constants after C2 itself decides to inline.                                                                                                                                                                               |
| **5. Ordinary medium helpers (`effectiveDelta > 6 B`, no HIR-unlocking synergy)** (`HitRecord.create`, `copyBytes`, `resolveSeqTable`, `BackBitReader.refill`, validation helpers) | **HotSpot C2 (`> 300 B`)**                                     | Once inlining would push the caller past C2's `FreqInlineSize` budget, leaving the call as a nominal `$spec` invocation lets C2 keep the caller `<= 325 B` (inlineable into outer callers) and use dynamic MDO frequencies to inline hot inner calls while keeping cold branches out-of-line. |

---

## 2. Settled Design Decisions (`BIP063-D1`–`BIP063-D6`)

All six architectural decisions were settled ahead of implementation:

- **`BIP063-D1` — Calibrated HIR-to-JVM-bytecode size estimator (`JvmBytecodeEstimator`) in `babble-core`:**
  Estimate encompassing-owner bytecode size and per-call-site net bytecode growth (`rawNetDelta`) directly in JVM bytecode bytes inside `org.babblelang.opt.hir` without importing ASM or `babble-backend-jvm`. `rawNetDelta` accounts for both the eliminated `$spec`/dynamic call-site dispatch frame (`11–23 B` in `CallEmitter`) and `InlinePass`'s actual parameter-substitution rules (`Const`, read-only `VarRead`, single-use `ThisFieldGet`, `borrow` `FunctionRef`, single-use pure `JavaMethodCall`), naturally giving shrinking/trivial wrappers `rawNetDelta <= 6 B` (often `< 0 B`). *(Rejected: uniform HIR node-count proxy; backend ASM trial-emission SPI in `PassContext`.)*
- **`BIP063-D2` — Threshold penalty with explicit HIR-synergy credits under a hard OSR ceiling:**
  Below the caller byte threshold, `InlinePass` inlines any eligible candidate (`calleeNodes <= MAX_INLINE_NODES`) outside unconditional `Throw` branches. Once an inline would exceed the caller byte threshold, `InlinePass` raises the cost bar so ordinary medium helpers (`effectiveDelta > 6 B`) are delegated to HotSpot C2, while granting explicit **HIR-synergy eligibility** to: (a) trivial/shrinking callees (`effectiveDelta <= 6 B`, matching HotSpot `MaxTrivialSize`), (b) `borrow`-lambda `FunctionRef` devirtualization, (c) non-escaping `fastRecord` `RecordNew` producers (SROA), and (d) branch-folding `Const`-argument specializations—all bounded by a hard OSR-safe ceiling (`4,000 B`, half of HotSpot's `8,000 B` `HugeMethodLimit`), above which only bytecode-non-growing (`effectiveDelta <= 0 B`) inlines are permitted. *(Rejected: flat trivial-only cutoff above `325 B`; structural-blind smooth size ramp.)*
- **`BIP063-D3` — Post-simplification `effectiveDelta` & strict cliff protection vs. already-above-cliff regime:**
  Avoid false-positive synergy credits by computing **post-simplification `effectiveDelta`**:
  1. **SROA credit** discounts `RecordNew` construction overhead *only* when the callee's result is a `fastRecord` `RecordNew` **and** the call site sits in a non-escaping consumer context (local `def`/`var` binding or assignment, `ThisFieldGet` projection, `Match` scrutinee, or `borrow`/unboxed call argument—never `Return`, `Throw`, field/array store, or escaping argument, preventing `return HitRecord.create(...)` from claiming SROA credit).
  2. **`Const`-branch credit** discounts dead arm bytes *only* when at least one `Const` call argument binds a non-mutated parameter tested in a top-level/nested `If` condition or `Match` scrutinee in the callee (preventing `validateSlice(n, 0, len, "x")` from claiming folding credit when `0` folds no branch).
  3. **Two caller regimes:**
     - **Crossing the cliff (`callerBytes <= T` and `callerBytes + effectiveDelta > T`):** strictly protect the caller's own C2 inlineability—allow crossing `T` *only* for trivial `effectiveDelta <= 6 B` or `borrow`-lambda `FunctionRef` devirtualization (capped at `T + 25 B`, i.e., `<= 325 B`). If `callerBytes + effectiveDelta > T`, defer inlining; if Round 1 `ScalarReplacePass` + `HirDcePass` shrink the caller, Round 2 re-evaluates against the shrunk size.
     - **Already above the cliff (`T < callerBytes <= 4,000 B`):** the caller has already forfeited C2 callee-inlineability, so allow all four synergy classes (`effectiveDelta <= 6 B`, `borrow`-lambda, non-escaping SROA `RecordNew`, and branch-folding `Const`-arg callees up to `MAX_INLINE_NODES = 35`) so long as `callerBytes + effectiveDelta <= 4,000 B`, while leaving all ordinary helpers out-of-line for C2's MDO profiler.
       *(Rejected: uniform `netDelta / 3` divisor across escaping/non-folding calls; hard wall forbidding `<= 6 B` / `borrow`-lambda inlines near `300–325 B`.)*
- **`BIP063-D4` — Priority-ranked candidate selection in the sizing pre-scan + cold `Throw`-branch guard:**
  Piggyback candidate discovery onto the linear `O(N)` initial caller-sizing walk of each owner, recording `(loopDepth, inThrowBranch, synergyTier, effectiveDelta, lexicalIndex)` per call site:
  - **Cold `Throw`-branch guard:** inside any `If` branch or `Match` arm that deterministically terminates in `HirExpr.Throw`, suppress all non-trivial (`effectiveDelta > 6 B`) ordinary and SROA/`Const` inlines—even when `callerBytes < T`—so cold exception-formatting paths never consume a hot method's `300 B` C2 budget.
  - **Priority ranking:** rank eligible sites by (1) trivial `effectiveDelta <= 6 B` & `borrow`-lambda `FunctionRef`, (2) verified SROA / branch-folding `Const` synergy (`loopDepth` descending, `effectiveDelta` ascending), and (3) ordinary helpers (`loopDepth > 0` inner loops before `loopDepth == 0`, `loopDepth` descending, `effectiveDelta` ascending, deterministic `lexicalIndex` tie-break); approve sites greedily against running `callerBytes`, then rewrite approved sites in one `HirRewriter` pass.
    *(Rejected: lexical greedy order where top-of-function setup/guard calls starve bottom-of-function `while`/`for` loops.)*
- **`BIP063-D5` — Owner scoping (`300 B` cliff on callables & constructors vs. `4,000 B` ceiling on one-shot initializers):**
  Apply the `T = 300 B` `FreqInlineSize` cliff model to repeatedly-invoked callable owners—all `HirFunction`s (`fn$...$spec`, `m$...$spec`, static methods, lambdas) and class `HirConstructor`s / `HirClass.body()` (`<init>` / `cls$...`, preserving C2 constructor inlining and Escape Analysis)—while applying only the `4,000 B` OSR-safe `HugeMethodLimit` ceiling (plus the cold `Throw`-branch guard) to one-shot module/type initializers (`module.topLevelStatements()` `script(...)`, `HirClass.staticBlock()`, `HirInterface.staticBlock()`, and `HirEnumInfo` initializers), which execute once at load time and are never C2-inlined as callees. *(Rejected: throttling module `script(...)` at `300 B`; exempting constructors from the `300 B` cliff.)*
- **`BIP063-D6` — Target gating (`CompilationTarget.JVM` only) and `-Dbabble.jvmInlineBytes=300` tuning knob:**
  Gate the entire byte-cost model strictly on `context.target() == CompilationTarget.JVM`, leaving WebAssembly 3.0 (`WASM_JS`, `WASM_BARE`) 100% unchanged. Default `babble.jvmInlineBytes` to **`300`** (~8% headroom below C2's `325 B` cliff to absorb wide local-slot `slot >= 4` and constant-pool encoding variance so emitted methods reliably measure `<= 325 B` in `javap -c`), read per `InlinePass.run()` invocation, where any negative value (`-Dbabble.jvmInlineBytes=-1`) disables the caller-byte cap for clean A/B benchmarking while `-Dbabble.inlineNodes` (`35` default, `0` disables all inlining) retains its existing semantics across all targets. *(Rejected: unpadded `325` target risking silent `326–335 B` ASM overflows; hardcoded constant with no A/B benchmark property.)*

---

## 3. Technical Design

### 3.1 Pipeline Placement & Target Gating

```mermaid
flowchart TD
    IN["PassManager Round r (1..3)\nInlinePass.run(module, context)"]
    TGT{"context.target() == JVM\n&& jvmInlineBytes >= 0?"}
    WASM["Existing Wasm / unlimited path:\ncalleeNodes <= MAX_INLINE_NODES (35)\nbudget <= MAX_INLINES_PER_OWNER (32)"]
    PRE["Per-owner O(N) Pre-Scan\n(JvmBytecodeEstimator + CandidateCollector)\n1. Estimate initial callerBytes\n2. Collect call sites with loopDepth,\n   inThrowBranch, synergyTier, effectiveDelta"]
    RANK["Priority-Rank & Budget Approval\nTier 0: effectiveDelta <= 6 B & borrow FunctionRef\nTier 1: Non-escaping SROA & folding Const-arg\nTier 2: Ordinary (loopDepth > 0 first, small delta)\nEnforce 300 B callable cliff & 4,000 B hard ceiling"]
    RW["HirRewriter Pass\nInline approved call-site identities\n(respecting MAX_INLINES_PER_OWNER = 32)"]
    DOWN["Downstream Passes in Round r\nScalarReplacePass -> FbipReusePass ->\nHirDcePass -> HirLicmPass -> HirPredicateReorder"]

    IN --> TGT
    TGT -->|"No (WASM_JS / WASM_BARE / -1)"| WASM
    TGT -->|"Yes (JVM, default 300 B)"| PRE
    PRE --> RANK --> RW --> DOWN
    DOWN -.->|"Next round re-estimates\npost-SROA / post-DCE callerBytes"| IN
```

Because `PassManager` runs `InlinePass` inside its bounded fixed-point loop (`MAX_ITERATIONS = 3`) ahead of `ScalarReplacePass` and `HirDcePass`, re-estimating `callerBytes` fresh at the start of each round gives `InlinePass` automatic feedback from downstream passes: when Round 1 inlines `Vec3` helpers and `ScalarReplacePass` + `HirDcePass` collapse temporary records and dead branches, Round 2 sees the true shrunk bytecode estimate without speculative over-crediting.

### 3.2 `JvmBytecodeEstimator`: Calibrated HIR Byte Weights (`BIP063-D1`)

`JvmBytecodeEstimator` is a pure, allocation-free static helper in `org.babblelang.opt.hir` calibrated against `babble-backend-jvm` (`HirEmitter`, `CallEmitter`, `AssignAndMemberEmitter`, `JvmOpEmitter`, `LoopEmitter`, `MatchEmitter`, and `MethodEntryEmitter` post-`BIP061`).

#### A. Owner Prologue & Epilogue Baseline

| Owner kind                                           | Estimated base bytes | Emitted JVM instructions accounted for                                                                                                             |
|:-----------------------------------------------------|---------------------:|:---------------------------------------------------------------------------------------------------------------------------------------------------|
| `HirFunction` (free / static method)                 |                `5 B` | Direct typed entry (`Namespace` extraction `+9 B` only when `NameRead`/`NameAssign` present) + typed return (`ireturn`/`dreturn`/`areturn` `1 B`)  |
| `HirFunction` (compiled instance method)             |                `5 B` | `aload_0` receiver ready in slot 0 (`closure()` `+9 B` only when `NameRead`/`NameAssign` present) + typed return                                   |
| `HirConstructor` / `HirClass.body()`                 |             `6–11 B` | `aload_0; invokespecial Object.<init>; ...; return` (`6 B` on invariant top-level `$babble$class$static` types per `BIP065-D5`; `11 B` if lexical) |
| One-shot `script(...)` / `staticBlock` / `enum` init |                `8 B` | Top-level entry & `areturn`/`return`                                                                                                               |

#### B. Expression & Pattern Byte Weights (`HirExpr` / `HirPattern`)

Weights reflect average post-`BIP061` `$spec` emission assuming conservative 2-byte local-slot instructions (`iload`/`dload`/`aload` with `slot >= 4`) once an owner declares `> 2` parameters/locals:

| `HirExpr` / construct                                                                                              |      Base bytes (+ children) | Calibration rationale (`babble-backend-jvm`)                                                                                                                                                                                                                                                           |
|:-------------------------------------------------------------------------------------------------------------------|-----------------------------:|:-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| Zero-cost wrappers (`Narrow`, `Move`, `Freeze`, `TypeApply`, non-scope `Block`)                                    |                        `0 B` | `HirExpr.isZeroCostWrapper() == true`; only children emit bytecode.                                                                                                                                                                                                                                    |
| `Literally`                                                                                                        |                 `body bytes` | Transparent at emission time (`BIP048`); no inlining occurs inside.                                                                                                                                                                                                                                    |
| `Const`                                                                                                            |                      `1–3 B` | `null`/`bool`/`-1..5`/`0.0`/`1.0` → `1 B` (`iconst`/`dconst`); `byte`/`short` or small `ldc` → `2 B`; `ldc2_w` (`long`/`double`) → `3 B`.                                                                                                                                                              |
| `VarRead` / `ThisRef` / `RecurseRef`                                                                               |                      `1–2 B` | `aload_0` (`1 B`) for `ThisRef`; `1 B` (`*load_0..3`) or `2 B` (`*load slot`) for frame locals (`+3 B` if `var.cell()`).                                                                                                                                                                               |
| `NameRead`                                                                                                         |                        `7 B` | `aload ns` (`2 B`) + `invokedynamic name` (`5 B`).                                                                                                                                                                                                                                                     |
| `ModuleExportGet`                                                                                                  |           `5 B` (+ receiver) | Receiver (`NameRead` `7 B`) + `invokedynamic select` (`5 B`) = `12 B` total.                                                                                                                                                                                                                           |
| `FunctionRef` / `EnumConstRef` / `CoreCollectionRef` / `CoreExceptionRef`                                          |                      `3–4 B` | `getstatic` (`3 B`; `+1 B` if extra load).                                                                                                                                                                                                                                                             |
| `Def` (frame `HirVar`) / `VarAssign`                                                                               |              `2 B` (+ value) | `*store slot` (`2 B`; `+4 B` for compound read-op-store or cell `.value` putfield).                                                                                                                                                                                                                    |
| `Def` (namespace / member / static) / `NameAssign`                                                                 |            `7–9 B` (+ value) | `aload ns/this` + `ldc` + runtime/field store.                                                                                                                                                                                                                                                         |
| `ThisFieldGet`                                                                                                     |         `3–4 B` (+ receiver) | `getfield` (`3 B`; `definitelyDefined == false` adds `+6 B` `ldc + Classes.member`; `requireScope` `+5 B` only when `!receiver.meta().nonNull()`).                                                                                                                                                     |
| `ThisFieldInit` / `ThisFieldAssign`                                                                                |        `3–5 B` (+ recv, val) | `putfield` (`3 B`; compound operator `+4 B`).                                                                                                                                                                                                                                                          |
| `JavaFieldGet` / `JavaFieldAssign`                                                                                 |        `3 B` (+ recv?, val?) | `getstatic`/`getfield`/`putstatic`/`putfield` (`3 B`; `0 B` for `pureStaticReceiver`).                                                                                                                                                                                                                 |
| `DynamicSelect` / `DynamicFieldAssign`                                                                             |       `7–9 B` (+ recv, val?) | `aload rt` + `invokedynamic select/setMember`.                                                                                                                                                                                                                                                         |
| `Unary`                                                                                                            |          `1–4 B` (+ operand) | Primitive `ineg`/`dneg` (`1 B`), `not`/`bit_not` (`2–3 B`), boxed operator call (`4 B`).                                                                                                                                                                                                               |
| `Binary`                                                                                                           |      `1–6 B` (+ left, right) | Primitive arithmetic/bitwise (`iadd`, `dadd`, `ishl`, `ixor`: `1 B`); IEEE-754 `dcmpl`+branch/bool (`4–6 B` standalone, `1–3 B` inside `If`/`While` test); `FLOOR_DIV`/`MOD` when unsigned-proven (`1 B`) else `invokestatic Math.floorDiv/Mod` (`3 B`); `String` `+` / boxed `Operators.*` (`5–8 B`). |
| `Logic` (`and` / `or`)                                                                                             |        `4 B` (+ left, right) | Conditional jump + short-circuit boolean merge (`ifeq`/`goto`/`iconst`).                                                                                                                                                                                                                               |
| `ProvenConvert` / `Convert` / `Widen`                                                                              |             `0–5 B` (+ expr) | `ProvenConvert` (`BIP064-I2`) `0 B` same carrier / `1 B` primitive cast; boxing/unboxing `3 B`; checked narrowing `Convert` `5 B` (`ldc + check*`).                                                                                                                                                    |
| `Is` / `As` / `NonNull`                                                                                            |             `3–8 B` (+ expr) | Direct `instanceof`/`checkcast` (`3 B`, `BIP061-I6`); `Types.check` descriptor fallback (`7 B`); `NonNull` check (`5 B`, `0 B` if `meta.nonNull()`).                                                                                                                                                   |
| `ArrayCreate` / `ArrayOp`                                                                                          |         `1–6 B` (+ children) | `newarray`/`anewarray` (`2–3 B`); `arraylength` (`1 B`), `baload`/`iaload`/`bastore`/`iastore` (`1 B`, plus `+3 B` if index conversion/wrap).                                                                                                                                                          |
| `Range`                                                                                                            |     `12 B` (+ lo, hi, step?) | `Ranges.of(...)` call (`0 B` when deforested as `For.CountedRangeLoop`).                                                                                                                                                                                                                               |
| `If`                                                                                                               |       `4–7 B` (+ cond, arms) | `if*` branch (`3 B`) + `goto` (`3 B` when `else` present) + null-default `1 B` when statement-valued without `else`.                                                                                                                                                                                   |
| `While`                                                                                                            |         `6 B` (+ cond, body) | Loop back-edge `goto` (`3 B`) + condition jump (`3 B`).                                                                                                                                                                                                                                                |
| `For`                                                                                                              |     `12–28 B` (+ iter, body) | `CountedRangeLoop` / primitive array / indexed `list` (`BIP061-I6`): `~12–16 B` counter header; generic `Iterator` loop: `~28 B`.                                                                                                                                                                      |
| `Match`                                                                                                            |    `6 B` (+ scrutinee, arms) | Scrutinee spill + per-arm pattern test (`Const`/`BabbleEnumConst` `4 B`, `Relational` `4 B`, `RangeTest` `8 B`, `TypeTest` `4–7 B`, `RecordDestructure` `6 B` + fields, `SequenceDestructure` `10 B` + elems) + `goto` (`3 B`/arm).                                                                    |
| `Break` / `Continue` / `Return`                                                                                    |             `1–3 B` (+ val?) | `goto` (`3 B`) or `*return` (`1 B`).                                                                                                                                                                                                                                                                   |
| `Throw`                                                                                                            |               `4 B` (+ expr) | `invokestatic Exceptions.toThrowable` (`3 B`) + `athrow` (`1 B`).                                                                                                                                                                                                                                      |
| `DirectNew` (`RecordNew` / direct `class` `new`)                                                                   |               `7 B` (+ args) | `new <Class>; dup; <args>; invokespecial <Class>.<init>` (`BIP065-I3`; `+3 B` if lexical `classRef`; `$new` `invokestatic` `4 B` if `hasOptionalMask`).                                                                                                                                                |
| `RecordReuse`                                                                                                      |     `4 B` (+ target, fields) | In-place `putfield` (`3 B` per mutated field) + reload target (`1 B`).                                                                                                                                                                                                                                 |
| `DirectBabbleCall`                                                                                                 |    `3–9 B` (+ callee?, args) | `3 B` (`invokestatic <OwnerBa>.<fn>`, `0 B` callee!) on capture-free static functions (`BIP065-I2`); `9 B` (+ callee) on closure-capturing functions (`+1–2 B` if `hasOptionalMask`).                                                                                                                  |
| `DirectThisMethodCall`                                                                                             |     `3 B` (+ receiver, args) | Direct `invokevirtual <Class>.<method>` (`BIP065-I1`/`BIP065-I2`; `+1–2 B` if `hasOptionalMask`; `+5 B` if nullable `requireScope` needed).                                                                                                                                                            |
| `DirectStaticMethodCall`                                                                                           | `3–15 B` (+ receiver?, args) | `3 B` (`invokestatic <OwnerBa>.<fn>`, `0 B` receiver when pure & `definitelyDefined`) on capture-free `static (...)` methods (`BIP065-D3`); `15 B` (+ receiver) otherwise.                                                                                                                             |
| `InterfaceCall`                                                                                                    |     `5 B` (+ receiver, args) | `[requireScope]` + `invokeinterface <Iface>.<method>` (`5 B`, `ScriptRuntime` dropped per `BIP065-I1`).                                                                                                                                                                                                |
| `JavaMethodCall` / `JavaConstructorCall`                                                                           |      `3–7 B` (+ recv?, args) | `invokestatic`/`invokevirtual` (`3 B`), `invokeinterface` (`5 B`), `new + dup + invokespecial` (`7 B`).                                                                                                                                                                                                |
| `CoreCollectionCall` / `CoreMethodCall`                                                                            |            `5–10 B` (+ args) | Direct `CoreCollections.*` / `ArrayList.*` helper invocation.                                                                                                                                                                                                                                          |
| `SelfTailCall` / `SelfRecurseCall`                                                                                 |             `6–9 B` (+ args) | Parameter slot stores + `goto` (`SelfTailCall`), or `aload self/this/rt` + `invoke* $spec` (`SelfRecurseCall`).                                                                                                                                                                                        |
| `DynamicCall` / `SafeCall` / `OverloadDispatch` / `SuperCall`                                                      |   `12–20 B` (+ callee, args) | `aload rt` + `invokedynamic` / boxed `Object[]` marshaling.                                                                                                                                                                                                                                            |
| `JavaSamAdapt` / `SpreadAdapt` / `MakeOverloadSet` / `OverloadSelect` / `ClassExpr` / `InterfaceExpr` / `Parallel` |        `8–28 B` (+ children) | Adapter / metadata construction calls (note `ClassExpr`, `InterfaceExpr`, `Parallel`, `Try`, `FunctionRef` inside a callee already disqualify that callee from inlining).                                                                                                                              |

*(Whenever `expr.meta().checkedType() != null`, add `+6 B` for the trailing `Types.check` / `checkcast` boundary check.)*

#### C. Exact Call-Site `rawNetDelta` Formula

Because the call site's argument expressions `args[0..k-1]` (and method `receiver`, when read) are already counted inside `callerBytes`, `JvmBytecodeEstimator.estimateInlineDelta(...)` computes the **incremental** byte change of replacing `callExpr` with `performInline(...)` without double-counting arguments:

$$\text{rawNetDelta} = B_{\text{calleeBody}} + B_{\text{bindings}} + B_{\text{dupSubst}} - B_{\text{droppedArgs}} - B_{\text{callFrame}}$$

where:

1. $B_{\text{calleeBody}}$ is the estimated bytecode size of `calleeFn.body()` (unwrapping a trailing `Return(v)` into `v`, since an inlined call produces a value in-place rather than emitting `*return`).
2. $B_{\text{bindings}}$ adds `2 B` (`*store freshParam`) for each parameter **not** directly substituted by `InlinePass` (plus `2 B` for `$this` when a method receiver requires a fresh `$this` temp instead of direct `ThisRef`/`NameRead`/`VarRead`/`ThisFieldGet` substitution).
3. $B_{\text{dupSubst}}$ accounts for substituted expressions replacing `VarRead(param)` inside `calleeFn.body()`: `0 B` when `VarRead` or `Const` of equal size (`1–2 B`) replaces `VarRead(param)`, or $(u - 1) \cdot B_{\text{arg}}$ if an expression is duplicated across $u$ reads (note `InlinePass` restricts `ThisFieldGet` and pure `JavaMethodCall` substitution to `u <= 1` outside loops).
4. $B_{\text{droppedArgs}}$ subtracts `estimateExpr(arg)` for any pure substituted parameter read `0` times in `calleeFn.body()`.
5. $B_{\text{callFrame}}$ is the call-site dispatch bytecode **eliminated** by inlining (post-`BIP065`):
   - `DirectBabbleCall` (capture-free static function): `3 B` (`+optionalMask`; `0 B` callee when `definitelyDefined`), or `9 B + estimateExpr(callee)` when closure-capturing.
   - `DirectThisMethodCall`: `3 B` (`+optionalMask`).
   - `DirectStaticMethodCall`: `3 B` (`+optionalMask`; `0 B` receiver when pure & `definitelyDefined`) on capture-free `static (...)` methods, or `15 B` (`+optionalMask`) `+ estimateExpr(receiver)` otherwise.
   - Cross-module `DynamicCall(ModuleExportGet)`: `12 B` `+ estimateExpr(exp)` when `!keepCallee` (`~24 B`).

**Concrete sanity check on real Babble helpers (post-`BIP064` + post-`BIP065`):**

- `common.u8(v)` (`byte((v << 24) >> 24)`, `ProvenConvert` `i2b`): $B_{\text{calleeBody}} = 5\text{ B}$, $B_{\text{callFrame}} = 3\text{ B}$ → $\text{rawNetDelta} = \mathbf{+2\text{ B}}$ (`<= 6 B` `TRIVIAL` — always inlined!).
- `inc(x)` (`x + 1`): $B_{\text{calleeBody}} = 3\text{ B}$, $B_{\text{callFrame}} = 3\text{ B}$ → $\text{rawNetDelta} = \mathbf{0\text{ B}}$ (`TRIVIAL` — zero bytecode growth!).
- `ByteBuf.size()` (`this.len`): $B_{\text{calleeBody}} = 4\text{ B}$, $B_{\text{callFrame}} = 3\text{ B}$ → $\text{rawNetDelta} = \mathbf{+1\text{ B}}$ (`TRIVIAL` — always inlined!).
- `Vec3.plus(o)` (`Vec3(this.x + o.x, this.y + o.y, this.z + o.z)`): $B_{\text{calleeBody}} \approx 34\text{ B}$, $B_{\text{callFrame}} = 3\text{ B}$ → $\text{rawNetDelta} \approx +31\text{ B}$, and with non-escaping SROA credit ($-16\text{ B}$ for eliminated `DirectNew` + field loads), $\text{effectiveDelta} \approx \mathbf{+15\text{ B}}$ (`SROA_RECORD`).
- `HitRecord.create(...)` (`~28` HIR nodes, returned directly via `return HitRecord.create(...)`): $\text{rawNetDelta} \approx \mathbf{+68\text{ B}}$, escaping consumer → **no SROA discount** ($\text{effectiveDelta} = +68\text{ B}$).
- `common.copyBytes(...)` (`while` loop copying bytes): $\text{rawNetDelta} \approx \mathbf{+26\text{ B}}$, no synergy → inlines if caller stays `<= 300 B`, otherwise left to C2!

---

### 3.3 Post-Simplification `effectiveDelta` & Synergy Classification (`BIP063-D2`, `BIP063-D3`)

Each eligible call site is classified into one `SynergyKind` and assigned `effectiveDelta <= rawNetDelta`:

1. **`TRIVIAL` (`effectiveDelta <= 6 B`, HotSpot `MaxTrivialSize`):**
   Any call site whose `effectiveDelta` is `<= 6 B` (including all negative/zero-delta wrappers).
2. **`BORROW_LAMBDA`:**
   At least one parameter `p` of `calleeFn` has `p.isBorrow() == true` and receives a capture-free `HirExpr.FunctionRef` argument (`InlinePass` lines 881–888). Because the next round devirtualizes `DynamicCall`s on `p` and `HirDcePass` eliminates the closure value, `effectiveDelta` discounts `8 B` per devirtualized `DynamicCall` inside `calleeFn.body()`.
3. **`SROA_RECORD`:**
   `calleeFn`'s return expression produces a `RecordNew` of a `fastRecord` (`producesFastRecordNew(calleeTail, module)`), **and** the call site sits in a **non-escaping consumer position** tracked during the pre-scan:
   - RHS of a `HirExpr.Def` or `HirExpr.VarAssign` targeting a non-captured, non-escaping frame `HirVar` (verified via a whole-owner local escape pre-scan propagating transitive copy/branch aliases);
   - Receiver of `HirExpr.ThisFieldGet` (`(a + b).x`);
   - Scrutinee of `HirExpr.Match` (whose arms do not bind a whole-record variable without destructuring);
   - Argument to another `DirectBabbleCall` / `DirectStaticMethodCall` / `DirectThisMethodCall` / `InterfaceCall` whose corresponding parameter only projects fields of that parameter (`countOnlyVarFieldProjections > 0`) or has an unboxed `$u0` / `$unboxed` companion; or
   - Tail value of a transparent `Block` / `If` that itself sits in a non-escaping consumer position.
     *(Calls directly inside `Return`, `Throw`, `ThisFieldAssign`/`Init`, `ArrayOp` set, `CoreCollectionCall`, or non-borrowed escaping arguments are marked escaping and receive **zero** SROA discount.)*
     When non-escaping, `effectiveDelta` subtracts the eliminated `RecordNew` construction overhead (`12 B` + `3 B` per field store/load eliminated by `ScalarReplacePass`). If that brings `effectiveDelta <= 6 B`, it promotes to `TRIVIAL`.
4. **`CONST_FOLD`:**
   At least one call argument is `HirExpr.Const` bound to a non-assigned parameter `p`, and a shallow scan of `calleeFn.body()` confirms `p` appears directly in an `If` condition (`VarRead(p)`, `!p`, or `Binary`/`Is` comparing `p` against a `Const`) or as a `Match` scrutinee. When an `If` condition over `p` and `Const` evaluates statically to `true` or `false`, `effectiveDelta` subtracts `estimateExpr(deadArm) + 4 B` (branch instruction).
5. **`ORDINARY`:**
   All remaining eligible call sites (`effectiveDelta = rawNetDelta > 6 B`).

---

### 3.4 Owner Regimes, Cliff Protection & Priority Ranking (`BIP063-D3`, `BIP063-D4`, `BIP063-D5`)

Let:
- $T = \text{jvmInlineBytes}$ (default **`300 B`**, `-Dbabble.jvmInlineBytes`),
- $T_{\text{lambdaCliff}} = T + 25\text{ B}$ (**`325 B`**, C2's exact `FreqInlineSize` limit, used as the narrow overflow allowance for `BORROW_LAMBDA` sites when crossing $T$),
- $H = \max(4000\text{ B}, 2T)$ (**`4,000 B`**, the hard OSR-safe ceiling well below HotSpot's `8,000 B` `HugeMethodLimit`).

#### A. Cold `Throw`-Branch Suppression

During the pre-scan of an owner's HIR tree, entering an `If` branch (`thenBranch` or `elseBranch`) or `Match` arm whose trailing statement deterministically terminates in `HirExpr.Throw` (`terminatesInThrow(expr)` — recursing into `Block` tails and `If`s where both branches throw) sets `inThrowBranch = true`.

When `inThrowBranch == true`:
- `TRIVIAL` (`effectiveDelta <= 6 B`) and `BORROW_LAMBDA` sites remain eligible (they do not bloat bytecode or they eliminate closure allocations);
- All `ORDINARY`, `SROA_RECORD`, and `CONST_FOLD` sites with `effectiveDelta > 6 B` are **rejected immediately**, preserving the hot path's bytecode budget.

#### B. Priority Ordering Within an Owner

Collected candidate sites in an owner are sorted by `(priorityTier ASC, loopDepth DESC, effectiveDelta ASC, lexicalIndex ASC)`:

| `priorityTier` | Included candidates                                       | Rationale                                                                                                                                             |
|:--------------:|:----------------------------------------------------------|:------------------------------------------------------------------------------------------------------------------------------------------------------|
|     **0**      | `TRIVIAL` (`effectiveDelta <= 6 B`) and `BORROW_LAMBDA`   | Always net-shrinking/tiny or closure-eliminating; shrinking sites (`effectiveDelta < 0`) run first and *increase* available headroom for later tiers! |
|     **1**      | `SROA_RECORD` and `CONST_FOLD` (not in `inThrowBranch`)   | Unlock downstream `ScalarReplacePass` and branch pruning; inner loops (`loopDepth` higher) and smaller footprints win first.                          |
|     **2**      | `ORDINARY` with `loopDepth > 0` (not in `inThrowBranch`)  | Hot inner-loop helpers win `< 300 B` headroom ahead of one-shot prologue/epilogue helpers.                                                            |
|     **3**      | `ORDINARY` with `loopDepth == 0` (not in `inThrowBranch`) | One-shot non-loop helpers inline only if the entire owner still fits comfortably inside `300 B`.                                                      |

#### C. Approval Rules Against Running `callerBytes`

For each ranked candidate (up to `MAX_INLINES_PER_OWNER = 32` approved sites per round):

1. **Always allow bytecode-shrinking or zero-growth inlines (`effectiveDelta <= 0 B`):**
   Approved at any `callerBytes` (even above $H$), updating `callerBytes = Math.max(0, callerBytes + effectiveDelta)`.
2. **Hard ceiling guard (`callerBytes + effectiveDelta > H`):**
   Rejected whenever `effectiveDelta > 0 B` so no Babble method ever approaches HotSpot's `8,000 B` `HugeMethodLimit`.
3. **One-shot initializers (`ownerKind == ONE_SHOT`: `top-level` `script(...)`, `staticBlock`, `enum` inits; `BIP063-D5`):**
   Approved (since `inThrowBranch` was already filtered and `callerBytes + effectiveDelta <= H`), updating `callerBytes += effectiveDelta`.
4. **Callable owners (`ownerKind == CALLABLE`: `HirFunction`s, `HirConstructor`s, `HirClass.body()`; `BIP063-D3`, `BIP063-D5`):**
   - **Below cliff (`callerBytes + effectiveDelta <= T`):** Approved (`callerBytes += effectiveDelta`).
   - **Crossing cliff (`callerBytes <= T < callerBytes + effectiveDelta`):**
     - Approved if `kind == TRIVIAL` (`effectiveDelta <= 6 B` and `callerBytes + effectiveDelta <= T + 6`) or (`kind == BORROW_LAMBDA` and `callerBytes + effectiveDelta <= T_lambdaCliff`);
     - Otherwise **rejected** (protecting the caller's own C2 `FreqInlineSize` inlineability!).
   - **Already above cliff (`callerBytes > T` and `callerBytes + effectiveDelta <= H`):**
     - Approved if `kind` is `TRIVIAL`, `BORROW_LAMBDA`, `SROA_RECORD`, or `CONST_FOLD`;
     - **Rejected** if `kind == ORDINARY` (delegating last-mile profile-guided inlining to HotSpot C2!).

#### D. Nested Call-Site Identity Handling (`f(g(x))`)

Approved call sites are stored in an `IdentityHashMap`-backed `Set<HirExpr>` keyed on the **original** `HirExpr` record instance visited during the pre-scan. In `InlinePass.inlineExpr(expr, ...)`, checking `boolean approved = approvedSites == null || approvedSites.contains(expr)` *before* `HirRewriter.rewriteChildren(expr, ...)` guarantees that when `g(x)` is inlined inside `f(g(x))` (producing a new `cur` record for `f(...)`), `f(...)`'s approval decision remains bound to its exact pre-scan identity.

---

## 4. Implementation Plan (`BIP063-I1`–`BIP063-I2`)

| Phase           | Deliverables                                                                                                                                                                                                                                                                                                                                                                                           | Primary files touched                                                                                                                                                                      | Coverage scope(s)                    |
|:----------------|:-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|:-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|:-------------------------------------|
| **`BIP063-I1`** | Implement `JvmBytecodeEstimator` (calibrated `HirExpr`/`HirPattern`/prologue byte weights, `rawNetDelta`, non-escaping `SROA_RECORD` & `CONST_FOLD` `effectiveDelta`, `terminatesInThrow`) and priority-ranked JVM cost model in `InlinePass` (`-Dbabble.jvmInlineBytes=300`, `< 0` unlimited, `CompilationTarget.JVM`-gated, `CALLABLE` `300 B` cliff vs. `ONE_SHOT` `4,000 B` OSR ceiling)           | `babble-core/.../opt/hir/JvmBytecodeEstimator.java` *(new)*, `babble-core/.../opt/hir/InlinePass.java`                                                                                     | `Optimizer (-O1)`                    |
| **`BIP063-I2`** | Empirical calibration & A/B benchmarking (`-Dbabble.jvmInlineBytes=300` vs. `-1`) with `javap -c` method-size audit and `-XX:+PrintInlining` across `examples/raytracer`, `babble-zstd`, and `Benchmarks` (`argon`); `.batest.md` HIR golden & `-crib` coverage/soundness specs; update `README.md`, `AGENTS.md`, `docs/ARCHITECTURE.md`, and [BIP045](../05-reference/bip045_the-optimization-zoo.md) | `babble-tests/src/test/batest/compiler/...`, `babble-tests/src/test/java/...`, `README.md`, `AGENTS.md`, `docs/ARCHITECTURE.md`, `docs/design/05-reference/bip045_the-optimization-zoo.md` | `Optimizer (-O1)`, `Optimizer (-O2)` |

All production files stay well under Babble's 1,250-LOC soft limit (`InlinePass.java` is currently `1,148` LOC, so keeping `JvmBytecodeEstimator` + candidate ranking in a dedicated package-private helper class in `org.babblelang.opt.hir` keeps both files comfortably below `1,250` LOC).

> [!NOTE]
> **Unified 3-stage pipeline with [BIP064](bip064_zstd-profile-guided-hir-and-jvm-optimizations.md) and [BIP065](bip065_idiomatic-jvm-codegen-and-synthetic-cleanup.md):** Stage 1 (`BIP064-I1`–`BIP064-I3`) lands `HirTryNormalize` empty-stack loop OSR spilling (making `BIP063-D5`'s `4,000 B` `ONE_SHOT` ceiling OSR-compilable in HotSpot C1/C2), `HirExpr.ProvenConvert` (`0–1 B`), throwing cross-module inlining (`CrossModuleInlineExporter`), TDZ-safe `var` nominal fields, external `ThisFieldAssign`, and zero-`unwrap` typed `ArrayOp` (`1–3 B`). Stage 2 (`BIP065-I1`–`BIP065-I5`) lands ambient `ScriptRuntime.current()`, single unprefixed typed methods (`<= 240` slots), `3 B` static/virtual calls, `5 B` interface calls, `7 B` `DirectNew` (`NEW + <init>`), `$babble$class$static` hoisting, and `babble.<path>.<stem>` subpackages. Stage 3 then lands `BIP064-I4` (`-O2` `ArrayOp.COPY`/`FILL` & `VarHandle` LE fusion) followed immediately by `BIP063-I1`–`BIP063-I2`, so `JvmBytecodeEstimator` is calibrated once against the final idiomatic JVM bytecode (`BIP065` §5.3).

---

## 5. Verification & Benchmarking Protocol

1. **Calibration audit (`javap -c` vs. `JvmBytecodeEstimator`):**
   - Compare estimated HIR byte counts against actual emitted JVM `Code` attribute lengths (`javap -c -v`) across hot methods in `examples/raytracer` (`AABB.hit`, `Sphere.hit`, `Box.hit`, `Quad.hit`, `SdfRoundBox.distance`, `SdfBoxFrame.distance`, `Camera.traceRay`) and `babble-zstd` (`common.*`, `seq.decodeCompressedBlock`, `fse.*`, `huff.*`, `lz77.*`), verifying that callable methods approved up to the `300 B` HIR cliff reliably emit `<= 325 B` of JVM bytecode.
2. **A/B wall-clock & `-XX:+PrintInlining` benchmarks (`-Dbabble.jvmInlineBytes=300` vs. `-1`):**
   - Measure standalone AOT JAR performance (`-Xms1g -Xmx1g -XX:+UseParallelGC`) and inspect HotSpot C2 `-XX:+UnlockDiagnosticVMOptions -XX:+PrintInlining` logs across:
     - `examples/raytracer` (`cover`, `sdf-cube`, `cornell-box` at `-O1` and `-O2`), checking C2 `inline (hot)` vs. `hot method too big` transitions and JFR allocation parity (verifying zero SROA regression on `Vec3`/`Interval`);
     - `babble-zstd` compression & decompression throughput across strategies (`FAST`, `DFast`, `GREEDY`, `LAZY`, `LAZY2`);
     - `org.babblelang.bench.Benchmarks` (`argon` and microbenchmarks).
   - Confirm byte-for-byte `examples/raytracer/assets/scene.ppm` parity and zero changes on WebAssembly 3.0 (`wasm-js`, `wasm-bare`).
3. **`-crib` coverage & `BIP032` soundness sweep (`BIP041`):**
   - Add dedicated `.batest.md` compiler specs testing:
     - Inner-loop ordinary calls winning the `300 B` budget ahead of top-of-function non-loop calls;
     - Cold `if ... then throw makeError(...)` calls staying out-of-line while hot-path calls inline;
     - Escaping `return MakeRecord(...)` blocked from crossing `300 B` while non-escaping `def r = MakeRecord(...); r.x` earns SROA credit and scalarizes;
     - `TRIVIAL` (`<= 6 B`), `BORROW_LAMBDA`, `SROA_RECORD`, and `CONST_FOLD` continuing to inline inside `> 300 B` functions while `ORDINARY` helpers stay out-of-line for C2;
     - One-shot `top-level:` scripts continuing to inline ordinary helpers above `300 B` (below `4,000 B`);
     - `WASM_JS` / `WASM_BARE` target continuing to inline `ORDINARY` helpers past `300 B` unchanged.
   - Add focused Java unit tests on `JvmBytecodeEstimator` / `InlinePass` (`@ResourceLock(Resources.GLOBAL)` for `-Dbabble.jvmInlineBytes` overrides and `4,000 B` ceiling boundary tests) to reach `>= 90%` line and branch coverage on all new/modified classes.
   - Run preemptive `BIP032` differential parity trials across `interpret`, `-O0`, `-O1`, `-O2`, and Wasm on nested `f(g(x))` partial-approval cases (e.g., `g` approved and `f` rejected, or `f` approved and `g` rejected, with side-effecting sibling arguments and exception line numbers/`InlineSite` stack traces per `BIP062`).

### 5.1 Empirical Calibration & HotSpot C2 `-XX:+PrintInlining` Results (`BIP063-I2`)

- **Binary `Code.code_length` audit (`-O2`, `-Dbabble.jvmInlineBytes=-1` vs. `300`):**
  - `examples/raytracer`: `0` regressions above `325 B` across `1,639` callable methods; `31/31` `$u0` unboxed interface companions preserved (`SdfBoxFrame.distance` `360 B` and `SdfRoundCone.distance` `328 B` keep zero `new Vec3` heap allocations via symmetric producer + field-projection consumer `SROA_RECORD` synergy); `Quad.hit` (`445 B -> 313 B`), `Quad.<init>` (`549 B -> 316 B`), and `Path.join` (`358 B -> 312 B`) rescued into HotSpot C2's `<= 325 B` `FreqInlineSize` budget; `TriceratopsBa.buildList` shrunk `6,874 B -> 6,142 B` (`-732 B`).
  - `babble-zstd`: `0` regressions above `325 B` across `521` callable methods; `DecodeBa.decompressSlice` rescued `435 B -> 299 B` (`<= 325 B`); hot-loop cold-branch bloat cut on `MatchFinder.searchAt` (`1,296 B -> 815 B`, `-37.1%`), `Decoder.step` (`1,790 B -> 1,642 B`), and `Encoder.emitBlock` (`601 B -> 478 B`).
- **HotSpot C2 `-XX:+PrintInlining` & parity:**
  - In `BVHNode::hit`, `Quad::hit` flipped from `failed to inline: hot method too big (445 bytes)` to `inline (hot) (313 bytes)` on hot bimodal `TypeProfile` call sites while remaining out-of-line on cold unexecuted sites (`cornell-box` `1.09 s -> 1.05 s`; `examples/raytracer/assets/scene.ppm` byte-for-byte identical; `babble-zstd` L3 32 KiB round-trip `~2.1–2.2 ms`).

---

## 6. References

- [BIP014 — Compiler optimization passes](../06-archived/bip014_optimization-passes.md)
- [BIP025 — Compiling Babble to WebAssembly 3.0 (`CompilationTarget`)](bip025_compile-to-wasm.md)
- [BIP039 — MIR deorbitation (unified structured `HIR`)](../06-archived/bip039_mir-deorbitation.md)
- [BIP045 — The Optimization Zoo](../05-reference/bip045_the-optimization-zoo.md)
- [BIP048 — The `literally` optimization guard](bip048_literally-optimization-guard.md)
- [BIP057 — Cranelift-style acyclic e-graph (`AEGraph`)](bip057_cranelift-style-acyclic-egraph.md)
- [BIP060 — `babble-zstd`: pure-Babble Zstandard (RFC 8878)](bip060_babble-zstd.md)
- [BIP061 — Profile-guided SROA, cross-module inlining, and JVM codegen optimizations](bip061_profile-guided-sroa-inlining-and-jvm-codegen.md)
- [BIP062 — Unified diagnostics, source spans, stack traces, and debug info](bip062_diagnostics-stack-traces-and-debug-info.md)
- [BIP064 — Zstandard-driven HIR and JVM backend optimizations](bip064_zstd-profile-guided-hir-and-jvm-optimizations.md)
- [BIP065 — Idiomatic JVM bytecode & synthetic wrapper elimination](bip065_idiomatic-jvm-codegen-and-synthetic-cleanup.md)
