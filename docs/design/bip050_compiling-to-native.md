# BIP050: Compiling Babble to Native

| | |
|---|---|
| **BIP** | 050 |
| **Date** | 2026-11-30 |
| **Status** | Draft (Options Survey & Architectural Blueprint with Recommended Path — `BIP050-Q1`–`Q7` open; `BIP050-P1`–`P5` tentative) |
| **Relates to** | Bytecode compiler, `RM001` typed primitive lowering & `RM003` interfaces ([bip001_bytecode-compiler.md](bip001_bytecode-compiler.md)), object model & `record`s ([bip002_object-model.md](bip002_object-model.md)), modules ([bip005_modules.md](bip005_modules.md)), `ModuleSource` & `babblec` AOT packaging ([bip006_module-sources-and-aot.md](bip006_module-sources-and-aot.md)), static effects, ownership & axioms (`RM002`/`RM007`/`RM008`/`RM009`, [bip007_effects.md](bip007_effects.md), [bip016_consolidating-effect-annotations.md](bip016_consolidating-effect-annotations.md), [bip017_higher-order-function-effects.md](bip017_higher-order-function-effects.md), [bip019_refactoring-axioms.md](bip019_refactoring-axioms.md), [bip030_axiom-nullability-and-inferred-effects.md](bip030_axiom-nullability-and-inferred-effects.md)), static typing, core types, arrays, calls, intersections & self tail calls ([bip008_static-typing.md](bip008_static-typing.md), [bip011_core-types.md](bip011_core-types.md), [bip020_array-types.md](bip020_array-types.md), [bip021_optional-variadic-overloaded-arguments.md](bip021_optional-variadic-overloaded-arguments.md), [bip022_intersection-types.md](bip022_intersection-types.md), [bip024_tail-calls.md](bip024_tail-calls.md)), unified structured `HIR`, `-O1`/`-O2` Nanopass optimizer, E-graph pipelines & scalar bounds ([bip014_optimization-passes.md](bip014_optimization-passes.md), [bip039_mir-deorbitation.md](bip039_mir-deorbitation.md), [bip042_egraph-pipeline-rewrites.md](bip042_egraph-pipeline-rewrites.md), [bip045_the-optimization-zoo.md](bip045_the-optimization-zoo.md), [bip047_scalar-bounds.md](bip047_scalar-bounds.md)), WebAssembly 3.0 backend ([bip025_compile-to-wasm.md](bip025_compile-to-wasm.md), `RM018`), exception handling ([bip028_exception-handling.md](bip028_exception-handling.md)), `.batest.md` v2 & IR goldens ([bip029_batest-v2-and-ir-goldens.md](bip029_batest-v2-and-ir-goldens.md)), ranges & floored division ([bip031_ranges.md](bip031_ranges.md), `RM019`), tensors ([bip033_tensors.md](bip033_tensors.md)), `def`/`var` immutability ([bip034_immutable-def-and-mutable-var.md](bip034_immutable-def-and-mutable-var.md)), pattern matching ([bip038_pattern-matching.md](bip038_pattern-matching.md), `RM024`), constructors ([bip040_constructors.md](bip040_constructors.md)), `-crib` ([bip041_crib-server.md](bip041_crib-server.md)), structured parallelism ([bip043_parallelism.md](bip043_parallelism.md)), and Babble static hierarchies ([bip044_babble-hierarchies.md](bip044_babble-hierarchies.md)) |
| **Scope** | Architectural evaluation of five options for compiling Babble programs to standalone native executables — (1) JVM bytecode + GraalVM Native Image, (2) WebAssembly 3.0 + Wasm-to-native AOT (Wasmtime, WAMR, Wasmer, `wasm2c`), (3) transpiling `HIR` to a native high-level language (Go, C++20/23, Rust, C11/23, plus honorable mentions), (4) direct pure-Java `HIR` → textual LLVM IR (`.ll`) + `clang`/`lld` (alongside QBE and Cranelift), and (5) a custom pure-Java native backend (`x86-64`/`AArch64`) — weighted for fast standalone cold start, peak compute throughput (matching/beating HotSpot C2 on `examples/raytracer/raytracer_ppm.ba` and future `BIP033` tensors), `x86-64`, `ARM64`, implicit SIMD auto-vectorization, and a stretch path to tiny-footprint microcontrollers (`ESP32` RISC-V/Xtensa) with a future GC-free Babble subset. Recommends **Option 4 (pure-Java `HIR` → textual LLVM IR `.ll`)** with phased pluggable memory management (Boehm GC → Perceus RC + ORC cycle collector → static no-GC subset), Compact Strings, uniform explicit error-return exceptions, generalized `BIP025` Portable Core, and zero-grammar-change C FFI axioms (`BIP050-Q1`–`Q7` open; `BIP050-P1`–`P5` tentative). |

---

## 1. Executive Summary & Motivation

Babble already executes on two distinct compilation targets beneath one front end: **JVM bytecode** (JIT and `babblec -target jvm` AOT jars, `BIP001`/`BIP006`) and **WebAssembly 3.0** (`babblec -target wasm-js`/`wasm-bare`, `BIP025`, `RM018`), both verified differentially against the tree-walking `Interpreter`. Yet neither existing target produces a **standalone native executable** that runs directly on bare OS hardware with zero runtime installation (no JRE, no Node.js/browser):

* `babblec -target jvm` produces tiny reproducible jars (`RuntimeShaker`, `java.base`-only), but still requires a JVM on the host, pays JVM startup and JIT warmup latency, and carries the memory overhead of a managed VM.
* `babblec -target wasm-js` / `wasm-bare` proved that Babble's language semantics decouple cleanly from the JVM, but still requires a WebAssembly 3.0 host engine (V8/Node.js, browser, or Wasmtime) and accepts WasmGC's sandbox and 128-bit SIMD ceiling.

At the same time, recent milestones gave Babble an unusually strong compiler foundation for native code generation:

1. **Unified, target-neutral structured `HIR` (`BIP025-I0`, `BIP039`):** [`HirModule`](../../src/main/java/org/babblelang/ir/hir/HirModule.java) and sealed [`HirExpr`](../../src/main/java/org/babblelang/ir/hir/HirExpr.java) are detached from both ANTLR4 and JVM class metadata, and already feed a shared `-O0`/`-O1`/`-O2` Nanopass optimizer (`PassManager`, `HirSccpPass` with `BIP047` disjoint-interval `IntBounds` & BCE, `HirAeGraphPass`, `ScalarReplacePass` `O9`, `FbipReusePass` `O10`, `PipelineRewritePass` `BIP042` `O12`).
2. **Existing Portable Core boundary (`BIP025-D6`, `BIP025-D12`):** [`WasmPortabilityChecker`](../../src/main/java/org/babblelang/wasm/WasmPortabilityChecker.java) and [`src/main/java/org/babblelang/axioms/builtins.ba`](../../src/main/java/org/babblelang/axioms/builtins.ba) (indexed in [`src/main/java/org/babblelang/axioms/README.md`](../../src/main/java/org/babblelang/axioms/README.md)) already separate portable Babble (including [`examples/raytracer/raytracer_ppm.ba`](../../examples/raytracer/raytracer_ppm.ba) and all portable `.batest.md` specs) from JVM-only `java.*` interop.
3. **Rich static proof metadata (`BIP044`, `BIP047`):** Every `HIR` expression and function already carries inferred `pure`, `nothrow`, `@TERMINATING`, `unique`, `@BORROWED`, `frozen`, `ModalKindTable` deep immutability/acyclicity, and `IntBounds` ranges — the exact facts native optimizers and ownership-aware memory managers crave.

```mermaid
flowchart LR
    SRC["Babble Source (.ba)"] --> FRONT["Shared Front End\n(AST -> TypeChecker -> EffectChecker -> HirBuilder)"]
    FRONT --> OPT["Shared HIR Optimizer\n(-O0 / -O1 / -O2:\nSCCP + IntBounds, AEGraph,\nSROA, FBIP, Pipelines)"]

    OPT --> JVM["JVM Backend\n(HirEmitter + RuntimeShaker)"]
    JVM --> OPT1["Option 1:\nGraalVM Native Image\n(native-image)"]

    OPT --> WASM["Wasm 3.0 Backend\n(WasmProgramLinker / WasmGC)"]
    WASM --> OPT2["Option 2:\nWasm -> Native AOT\n(Wasmtime .cwasm / WAMR / Wasmer)"]

    OPT --> OPT3["Option 3:\nHIR -> Native HLL Transpiler\n(Go / C++23 / Rust / C23)"]
    OPT --> OPT4["Option 4 (Recommended):\nPure-Java HIR -> LLVM IR (.ll)\n+ clang / lld"]
    OPT --> OPT5["Option 5:\nPure-Java Custom Backend\n(LIR + RegAlloc -> x86-64 / ARM64)"]
```

### Primary Priorities & Evaluation Criteria

This proposal evaluates all five options neutrally against the concrete priorities for Babble's native target:

1. **Fast CLI cold start & standalone single-file binaries** (sub-millisecond startup, no JRE or Node.js required on target machines).
2. **Peak compute throughput** — matching or beating HotSpot C2 `-O2` on floating-point and object-heavy workloads (`examples/raytracer/raytracer_ppm.ba` and future `BIP033` tensor kernels).
3. **First-class `x86-64` and `ARM64` (`AArch64`) support** across Linux, macOS, and Windows.
4. **SIMD support** — unlocking hardware vector instructions (`SSE`/`AVX2`/`AVX-512` on `x86-64`, `NEON`/`SVE` on `ARM64`) via implicit auto-vectorization in `BIP050` (deferring explicit SIMD types/hooks cleanly to `BIP033`).
5. **Stretch goal — tiny footprints (`ESP32` RISC-V / Xtensa, ~320–512 KB SRAM) with or without a GC:** exploring a future static **GC-free Babble subset** powered by `BIP044`'s `unique`, `@BORROWED`, `ScalarReplacePass`, and stack/static allocation.

### Recommended Direction (Subject to `BIP050-Q1`–`Q7`)

While Options 1 (GraalVM) and 2 (Wasmtime AOT) offer fast near-term packaging wins and **Go** has the clearest garbage-collected transpiler headstart, **Option 4 — a pure-Java `HIR` → textual LLVM IR (`.ll`) emitter invoking `clang`/`lld`** — is the strongest architectural fit across *all* five criteria simultaneously:

* Zero Maven/JNI dependencies (matching `BIP025-D2`'s pure-Java `WasmWriter`/`WatPrinter` discipline), with human-readable `.ll` goldens directly testable under `BIP029` `.batest.md`.
* Full `x86-64`, `ARM64`, `RISC-V`, and Espressif `Xtensa` backend reach plus world-class LLVM auto-vectorization (`AVX2`/`AVX-512`/`NEON`/`SVE`) directly fed by `BIP044`/`BIP047` metadata (`noalias`, `nounwind`, `!invariant.load`, `!range`).
* **Phased pluggable memory management** behind one allocator/ownership ABI: **Boehm GC** for rapid MVP bring-up → **Perceus RC + ORC trial-deletion cycle collector** exploiting `unique`/`@BORROWED`/`ModalKindTable`/`FbipReusePass` → **static `-gc none` subset** for `ESP32`.
* **Compact Strings** (Latin-1 / UTF-16) and a **uniform explicit error-return ABI** (`{ T, ptr }` only on throwing functions, bare `T` on `BIP016`-proven `nothrow` functions) that work identically across Linux, macOS, Windows, and `ESP32` with zero `libunwind`/`.eh_frame` bloat.

---

## 2. Target Criteria & Babble Runtime Semantic Constraints

### 2.1 Target Platform Matrix

| Tier | Target Architectures | Typical OS / Environment | Memory Budget | Primary Performance Goal |
|---|---|---|---|---|
| **Tier 1 (Core)** | `x86-64` (`AVX2`/`AVX-512`), `AArch64` (`NEON`/`SVE`) | Linux, macOS, Windows | MBs–GBs RAM | Match or beat HotSpot C2 `-O2` on Argon & `BIP033` tensors; <5 ms cold start; compact standalone binary. |
| **Tier 2 (Stretch — Embedded / MCU)** | `RISC-V 32` (`ESP32-C3`/`C6`/`P4`), `Xtensa` (`ESP32`/`ESP32-S3`) | ESP-IDF / FreeRTOS / bare metal | ~320–512 KB SRAM, ~1–4 MB Flash | Deterministic latency, zero or tiny runtime footprint, static **GC-free Babble subset** (`-gc none`). |

### 2.2 Semantic Invariants Required for `.batest.md` Parity

Any native target aiming for differential parity with `Interpreter`, JVM `-O0`/`-O1`/`-O2`, and WebAssembly 3.0 (`BIP025`) must preserve Babble's exact core semantics:

1. **All 8 scalars & wrap-around arithmetic (`BIP011`, `BIP031`):** `byte` (`i8`), `short` (`i16`), `int` (`i32`), `long` (`i64`), `float` (`f32`), `double` (`f64`), `bool` (`i1`/`i8`), `char` (`u16`). Integer `+`, `-`, `*`, and unary `-` wrap in two's complement (`-(-2147483648) == -2147483648`) — **never** signed-overflow undefined behavior. `/` is always IEEE-754 floating-point without trapping on zero; `//` and `mod` use floored division semantics (`BIP031`) and trap on zero divisor.
2. **Total-order floating-point comparisons (`Operators.java`):** Babble compares `float`/`double` via `Float.compare`/`Double.compare`, **not** raw IEEE-754 `<`/`==`: `NaN == NaN` is `true`, `NaN > +Infinity`, and `-0.0 < +0.0` (so `-0.0 == +0.0` is `false`).
3. **Truthiness (`Truth.java`):** `bool` is itself; numeric values are truthy iff `!= 0.0` (`NaN` is truthy); references are truthy iff non-null.
4. **Strings (`string`):** Immutable, indexed by UTF-16 `char` code units (`length()`, `charAt(i)`, `substring`, Java-compatible `hashCode`), plus `+` concatenation with `ErrorFormat` formatting (including `[a, b]` deep array formatting).
5. **Object model (`BIP002`, `BIP022`, `BIP034`, `BIP040`):** Babble classes and `record`s are **non-inheritable (`final`)** — there is no class subclassing! Classes implement zero or more Babble `interface`s (with default methods and `super(I).m()`), support intersection checks (`A & B`), `init` constructors with `this(...)` delegation and uninitialized-member guards, `object` singletons, `static` blocks, operator methods (`plus`..`neg`), and structural `equals`/`hashCode`/`toString` on `record`s.
6. **Covariant reference arrays & unboxed primitive arrays (`BIP020`):** `array of int` (`int[]`) and `array of int?` (`Integer[]`) are distinct at runtime; reference arrays support covariance with runtime `ArrayStoreException` checks, bounds checks (elided where `BIP047` proves `0 <= i < arr.size()`), deep content `==`, and `[a, b]` printing.
7. **Core collections & ranges (`BIP011`, `BIP013`, `BIP031`):** `list`, `set`, `sortedset`, `map`, `sortedmap`, `entry`, covariant `range of T` (`lo..hi`, `lo..<hi`), and `for x in xs` iteration (with allocation-free counted `for` loops).
8. **Closures, overloads, tail calls & pattern matching (`BIP021`, `BIP024`, `BIP034`, `BIP038`):** Value-captured `def`s (no cell allocation) alongside heap-allocated mutable `var` capture cells; optional, named, variadic (`xs: T...`), spread (`...e`), and closed `overload` calls; constant-stack `SelfTailCall`; expression-oriented `match` with destructuring and jump tables.
9. **Expression-oriented exceptions (`BIP028`):** `try`/`catch`/`finally`/`throw` supporting core `exception` (`message`, `cause`, `suppressed`), open nominal Babble throws (`record ParseError(...)`), and `finallyNothrow` suppression optimization.
10. **Multi-module static linking (`BIP005`, `BIP006`):** Cyclic-import registration (`$mod_state`), run-once module init, read-only exports, and reproducible builds.

---

## 3. Option 1 — JVM Bytecode + GraalVM Native Image

`BIP006` §9 originally parked GraalVM Native Image packaging in the backlog because `babblec -target jvm` already solves the hardest AOT prerequisite (compiling Babble modules into static `.class` files without ANTLR or ASM at runtime) and `RuntimeBoundaryTestCase` guarantees a `java.base`-only runtime (`~100 KB`).

### 3.1 Direct Codebase Audit of Babble's AOT Jar vs. GraalVM Closed-World Rules

Auditing [`Babblec.java`](../../src/main/java/org/babblelang/compiler/Babblec.java), [`Launcher.java`](../../src/main/java/org/babblelang/runtime/Launcher.java), [`Bootstrap.java`](../../src/main/java/org/babblelang/runtime/Bootstrap.java), [`BabbleObjects.java`](../../src/main/java/org/babblelang/runtime/BabbleObjects.java), [`Faces.java`](../../src/main/java/org/babblelang/runtime/Faces.java), and [`BabbleConstants.java`](../../src/main/java/org/babblelang/runtime/BabbleConstants.java) reveals **four concrete GraalVM Native Image friction points** (`[GRAAL-NI]`, `[GRAAL-DYN]`):

| Runtime Mechanism | Where in Babble | Why GraalVM Native Image Chokes | Concrete Fix in `babblec` |
|---|---|---|---|
| **Custom `invokedynamic` + `MutableCallSite`** | [`Bootstrap.java`](../../src/main/java/org/babblelang/runtime/Bootstrap.java) (`NameCache`, `CallCache`, `TypedCallCache`, `SelectCache`) | GraalVM supports `javac`-style static `invokedynamic` (lambdas, string concat), **not** custom bootstrap methods that mutate `MutableCallSite` targets via `MethodHandles.privateLookupIn` and `guardWithTest` chains at runtime (`[GRAAL-DYN]`). | Add a `-target jvm-static` / `noIndy` emission toggle in `HirEmitter`: `RM001`/`RM003`/`BIP034-I4` *already* emit direct `INVOKEVIRTUAL`/`INVOKEINTERFACE`/`GETFIELD`/`Module.exportAt` for statically typed hot paths, so only fallback dynamic call/select/name sites need direct static helper calls (`Calls.call`, `Members.select`, `Namespace.lookup`). |
| **Reflective `$babble$*` lookup & `Class.forName`** | [`BabbleObjects.java`](../../src/main/java/org/babblelang/runtime/BabbleObjects.java) (`COMPILED` `ClassValue` reflecting `$babble$class`/`$babble$field`/etc.); [`Launcher.java`](../../src/main/java/org/babblelang/runtime/Launcher.java) (`Class.forName` + `privateLookupIn` for `run` and `babble/$Implicits`) | Closed-world analysis drops unreferenced reflective fields/methods unless registered in metadata. | **100% deterministic:** `babblec` knows every compiled class and can auto-emit `META-INF/native-image/org.babblelang/program/reachability-metadata.json` (`[GRAAL-META]`) plus a generated static `babble/$Launcher` calling module `run` methods directly without `Class.forName`. |
| **Runtime `LambdaMetafactory` & `Proxy`** | [`Faces.java`](../../src/main/java/org/babblelang/runtime/Faces.java) (`buildSamFactory` calls `LambdaMetafactory.metafactory` at runtime; `Proxy.newProxyInstance` fallback) | Native Image forbids defining new hidden classes at runtime; dynamic proxies require compile-time interface-list registration. | Emit compile-time SAM adapter classes in `HirEmitter` for statically known Java functional interfaces (already known to `TypeChecker`!) and register any remaining proxy lists in `reachability-metadata.json`. |
| **`CONSTANT_Dynamic` (`condy`) & arbitrary `java.*` interop** | [`BabbleConstants.java`](../../src/main/java/org/babblelang/runtime/BabbleConstants.java); `JavaClass`/`JavaMethod`/`Overloads` | Simple `condy` bootstraps can fold at build time (or be replaced by `<clinit>` fields in static mode), but reflective `java.*` interop still needs metadata for third-party JDK/library classes. | Emit `<clinit>` constants in `jvm-static` mode; auto-emit reflection metadata for every `JavaClass`/`JavaMethod` resolved statically by `TypeChecker`, falling back to GraalVM's tracing agent for dynamic Java reflection. |

### 3.2 Evaluation Against `BIP050` Criteria

* **Pros:**
  * **Lowest engineering cost of all 5 options** (~500–1,000 LOC in `Babblec`/`HirEmitter`): zero new backend, zero new GC, zero runtime rewrite.
  * **Preserves full `java.*` interop:** Can compile even JVM-specific programs like [`examples/raytracer/raytracer_jvm.ba`](../../examples/raytracer/raytracer_jvm.ba) (using `BufferedImage`, `Thread`, `java.util.concurrent`).
  * **Good throughput & fast cold start (~10–30 ms):** Graal's optimizing compiler produces strong `x86-64` and `ARM64` code with auto-vectorization (Oracle GraalVM adds PGO/G1; GraalVM CE uses SerialGC without PGO, which can trail HotSpot C2 on heavy allocation/FP workloads).
* **Cons:**
  * **Large binaries & heavy build times:** Even a trivial program links SubstrateVM + `java.base` (~15–40 MB binaries), and `native-image` takes 30–90 seconds and several GB of RAM per build.
  * **No trivial cross-compilation:** Building `ARM64` or macOS/Windows binaries requires matching host OS/arch toolchains or containers.
  * **Zero path to `ESP32` or GC-free Babble:** SubstrateVM cannot target 320 KB microcontrollers (`RISC-V 32`/`Xtensa`), nor can it drop the GC for a deterministic no-GC subset.
  * **External GraalVM JDK dependency** (and licensing split between GraalVM CE vs. Oracle GraalVM for PGO/G1).

**Verdict:** Worth considering as an **independent optional packaging mode** (`babblec -target jvm-native`, tracked in `BIP050-Q7`) for users who specifically need `java.*` interop in a standalone binary, but **not** sufficient as Babble's primary native backend for tiny binaries, cross-compilation, peak CE throughput, or `ESP32` / no-GC exploration.

---

## 4. Option 2 — WebAssembly 3.0 + Wasm → Native AOT

Because `BIP025` (`RM018`) already compiles every portable Babble program (including unmodified `examples/raytracer/raytracer_ppm.ba` at `-O1` and `-O2`) to **WebAssembly 3.0** (`WasmGC` + typed function refs + `try_table`/`exnref` + `return_call`), a natural mirror to Option 1 is asking: *can we compile Babble's existing `.wasm` output ahead of time into a native executable?*

### 4.1 Survey of Wasm 3.0 → Native Toolchains (2026)

Crucially, Babble emits **WebAssembly 3.0** (`WasmGC` + `exnref` + tail calls), **not** Wasm 1.0/2.0 linear memory. That filters the Wasm-to-native ecosystem sharply:

| Toolchain | Wasm 3.0 (`WasmGC` + `exnref` + `return_call`) | Standalone Native Artifact | Architectures & SIMD | Footprint & Throughput | Fit for Babble |
|---|---|---|---|---|---|
| **Wasmtime 47+ AOT (`wasmtime compile`)** (`[WT-GC]`, `[WT-EH]`, `[WT-DOCS]`) | **Full, enabled by default** (July 2026) | `.cwasm` (native Cranelift machine code) embedded via `include_bytes!` into a tiny (~150-line) runtime-only Rust runner (no compiler bundled!) providing native `babble:env` (`stdout`/`stderr`/`args`/`Double.toString`/Unicode) | `x86-64`, `ARM64`, `RISC-V 64`; built-in `--target` cross-compilation; Wasm SIMD128 | ~4–8 MB binary; sub-ms cold start; true GC integration; **Cranelift lags LLVM/HotSpot C2 on tight FP/SIMD loops** | **Best Wasm → native path** — fastest way to get a standalone native binary reusing 100% of `BIP025`, but hits Cranelift's FP ceiling and cannot reach `ESP32` / no-GC. |
| **WAMR (`wamrc`)** (`[WAMR]`) | WasmGC + EH added in v2.2+, but full Wasm 3.0 (`exnref` + `return_call` + complex `rec` groups) in AOT mode needs verification | `.aot` / ELF object linked with lightweight C runtime | `x86-64`, `ARM64`, `RISC-V`, **`Xtensa` (`ESP32` port exists!)** | Sub-MB runtime footprint; fast cold start; LLVM-based `wamrc` AOT codegen | Intriguing embedded angle, **but** WasmGC + `exnref` inside 320 KB `ESP32` SRAM is tight and cannot strip the GC for a zero-GC subset. |
| **Wasmer (`wasmer create-exe`)** (`[WASMER]`) | Exceptions in Cranelift (Wasmer 7.0 + `libunwind`); WasmGC maturity trails Wasmtime | Single-command standalone native binary (requires local Clang/Zig linker) | `x86-64`, `ARM64` (Cranelift or LLVM backend) | ~5–15 MB binary; LLVM backend option improves throughput | Ergonomic CLI, but weaker WasmGC track record than Wasmtime and no `ESP32` / no-GC path. |
| **`wasm2c` (WABT)** (`[WASM2C]`) | **Poor fit:** Wasm 1.0/2.0 + basic EH only; no mature out-of-the-box WasmGC struct/array/subtyping + GC lowering | Portable C source + header | Anywhere a C compiler runs | Small, C-compiler-optimized | **Not viable** for Babble's WasmGC `.wasm` output without rewriting Babble's Wasm backend to linear memory. |
| **Node.js SEA** (`[NODE-SEA]`) / **GraalWasm + Native Image** | Full Wasm 3.0 (V8 / GraalWasm) | Single executable bundling entire Node.js (~80–100 MB) or SubstrateVM + GraalWasm | `x86-64`, `ARM64` | Huge binary; V8/SubstrateVM overhead | Packaging convenience, not true native compilation. |

### 4.2 Evaluation Against `BIP050` Criteria

* **Pros:**
  * **Zero new compiler backend:** Reuses 100% of `org.babblelang.wasm` (`BIP025`), needing only a small native `babble:env` runner (replacing `app.mjs`) and a `wasmtime compile` invocation.
  * **Built-in cross-compilation & sub-millisecond cold start:** `wasmtime compile --target aarch64-unknown-linux-gnu` cross-compiles natively with no C sysroot dance, and `.cwasm` `mmap`s instantly.
  * **Sandboxed by default:** Retains WebAssembly's memory-safety isolation for untrusted plugins.
* **Cons:**
  * **Peak compute ceiling:** Cranelift prioritizes fast compilation over aggressive loop/SLP auto-vectorization; Wasm is capped at 128-bit SIMD (no `AVX2` 256-bit / `AVX-512` / `SVE`); and WasmGC's immutable-record constraint (`BIP025-D11`) forces disabling `FbipReusePass` `RecordReuse`, leaving heap allocations on the table compared to native in-place reuse.
  * **Carries over `BIP025` §7.2 divergences** (fail-fast `ConcurrentModificationException`, exception class/message formatting) and **`.cwasm` version coupling** to a specific Wasmtime release.
  * **No true `ESP32` / no-GC path:** WasmGC fundamentally mandates a host garbage collector; you cannot erase the GC to compile a static `unique`-only `ESP32` firmware image.
  * **Native C/hardware FFI friction:** Crossing from WasmGC structs/arrays to raw C/OS pointers requires linear-memory marshaling (the same bottleneck that delayed `wasm-wasi` under `BIP025-D8`).

**Verdict:** Wasmtime AOT is a **strong quick-win baseline** (and an easy benchmark reference point for `BIP050-Q1`), but falls short on peak Argon/`BIP033` SIMD throughput, native C FFI ergonomics, and `ESP32` / no-GC compilation.

---

## 5. Option 3 — Transpiling `HIR` to a Native High-Level Language

Because Babble's `HIR` is already a typed, structured, target-neutral tree (`BIP039`), emitting readable source code in an existing native language delegates register allocation, ABI lowering, linking, and (for GC languages) memory management to a mature upstream toolchain.

### 5.1 Deep Dive: Comparing Candidate Target Languages

#### Go — *Strongest GC Headstart, Weakest Peak SIMD / MCU Story*

A garbage-collected language like **Go** (`[GO-GC]`) eliminates the single hardest subsystem of a native backend — memory management — on day one:

* **Where Go shines for Babble:**
  * **Built-in concurrent low-latency tri-color GC:** Zero shadow stacks, handles cyclic mutable `class`/`list`/`map` graphs natively, and lets us **re-enable `FbipReusePass` `RecordReuse`** (unlike WasmGC's `BIP025-D11`) because Go struct fields are freely mutable!
  * **Clean structural fit for Babble's object model:** Babble classes are `final` (no class inheritance!) — mapping directly to Go `struct`s + method sets, while Babble `interface`s map to Go interfaces (with an embedded bitset for `BIP022` `A & B` intersection checks). `array of T` maps to typed primitive slices `[]int32`..`[]float64` plus a `RefArray{elemType, data []any}` wrapper (identical to `BIP025`). Closures capture mutable `var`s via Go's automatic escape analysis.
  * **Fast builds, trivial cross-compilation & `BIP043` synergy:** `GOOS=linux GOARCH=arm64 go build` produces static single-file binaries (~2–5 MB) in under a second with zero C toolchain, and Go's goroutines + work-stealing scheduler map naturally onto draft `BIP043` `parallel (...)`.
* **Real friction points in Go:**
  1. **Peak FP & SIMD throughput ceiling:** Go's compiler (`gc`) optimizes conservatively compared to LLVM and HotSpot C2 — minimal loop auto-vectorization and no portable high-level SIMD vectorization (beyond hand-written assembly or experimental arch-specific intrinsics). On Argon and future `BIP033` tensor kernels, Go will typically trail HotSpot C2 and LLVM.
  2. **No guaranteed tail-call optimization (`BIP024`):** `SelfTailCall` must be lowered to a `for { ... continue }` loop (straightforward for self-tail-calls, matching `HirEmitter`, though mutual tail calls stay bounded by goroutine stack growth).
  3. **UTF-8 vs. UTF-16 `string` mismatch:** Go `string` is UTF-8 bytes; preserving Babble's UTF-16 `charAt`/`length`/`hashCode` requires wrapping a Compact String (`[]byte`/`[]uint16`) struct rather than using native Go strings everywhere.
  4. **Exception overhead (`BIP028`):** `defer`/`panic`/`recover` handles infrequent `try`/`catch`/`finally` cleanly (and `BIP016` `nothrow` avoids `defer` on pure functions), though hot exception paths are slower than error-return or zero-cost EH.
  5. **No `ESP32` / GC-free path:** Mainline Go cannot target `ESP32` or omit its runtime GC (~2 MB minimum binary). **TinyGo** (`[TINYGO]`) targets `ESP32-C3`/`C6` (RISC-V) via LLVM, *but* uses a simpler/slower conservative GC, lacks full mainline runtime parity, and still cannot turn Babble's `unique` ownership into zero-GC deterministic drops.

#### C++20 / C++23 — *Peak Throughput & Zero-Cost EH, Heavy Toolchain & No Built-In GC*

* **Pros:** Compiles via `clang++`/`g++` to top-tier `x86-64`/`ARM64` code with full `AVX2`/`AVX-512`/`NEON`/`SVE` auto-vectorization and **ESP-IDF `ESP32` (RISC-V & Xtensa)** support; C++ zero-cost Itanium exceptions + RAII destructors map cleanly onto `BIP028` `try`/`catch`/`finally`; `[[clang::musttail]]` supports tail calls; direct interop with C++ ML/tensor ecosystems (`BIP033`).
* **Cons:** **No built-in GC** — still requires choosing and maintaining Boehm GC, Perceus RC + cycle collector, or a custom GC (so you pay the full memory-management cost of LLVM anyway!). Signed integer overflow is UB in C++ (every `int`/`long` `+`/`-`/`*` must emit `int32_t(uint32_t(a) + uint32_t(b))` wrap-around casts). Slow C++ compilation times (heavy header parsing/templates) and ABI/toolchain fragility across MSVC/GCC/Clang.

#### Rust — *Borrow-Checker Impedance Mismatch on General Babble*

* **Pros:** LLVM backend (peak throughput, `x86-64`/`ARM64`, SIMD, `esp-rs` for `ESP32`), built-in wrapping arithmetic (`wrapping_add`), strong memory safety, Rayon for `BIP043`.
* **Cons:** **Fundamental semantic mismatch with general Babble:** Babble permits arbitrary shared mutable cyclic graphs (`var` fields, mutable `list`/`map`, closures capturing mutable `var` cells) on non-`unique` references. Transpiling general Babble to safe Rust forces `Rc<RefCell<...>>` / `Arc<Mutex<...>>` everywhere (slow, noisy, and leaks cycles without a custom cycle collector), while emitting `unsafe` + a custom GC defeats Rust's borrow checker while still paying `rustc`'s very slow compilation times. Additionally, `catch_unwind` is unsuitable for general `BIP028` exceptions. *(Note the irony: for the future **GC-free `unique`-only** Babble subset, Rust's ownership model would actually match nicely — just not for full Babble.)*

#### C11 / C23 (Lean 4 / Koka / Nim Style) — *Strongest Transpiler Runner-Up*

* **Pros:** Proven architecture for ownership/Perceus languages (**Lean 4**, **Koka**, **Nim**, **Gambit Scheme**). Ubiquitous compilers (`clang`, `gcc`, `zig cc` `[ZIG]` for effortless cross-compilation, and **ESP-IDF** for `ESP32`), much faster compile times than C++ or Rust, full control over object layout, Compact Strings, explicit error-return ABI, and pluggable memory management (Boehm GC → Perceus RC → zero-GC `ESP32`).
* **Cons:** Still requires unsigned wrap-around casts to avoid C signed-overflow UB; lacks direct access to LLVM-level precision hints (`!range` metadata from `BIP047` `IntBounds`, `!invariant.load` from `frozen`, `musttail`, exact `memory(none)` purity, and clean `.ll` golden inspection without C compiler middle-end guesswork); and still requires the exact same GC/Perceus runtime as LLVM IR.

#### Honorable Mentions

| Language | Why Notable | Why Not Primary for `BIP050` |
|---|---|---|
| **OCaml 5** | Native GC + multicore + fast native code + guaranteed tail calls + algebraic types | Niche host toolchain dependency; weak SIMD auto-vectorization; no `ESP32` / no-GC path. |
| **Zig** (`[ZIG]`) | Outstanding C/LLVM cross-compiler (`zig cc` is an ideal *linker/cross-compiler tool* for Option 4!) | No built-in GC as a transpilation target; fast-moving pre-1.0 language syntax. |
| **Nim** (`[NIM-MM]`) | Built-in ORC deterministic RC + cycle collector (great inspiration for §8!) | Niche toolchain dependency; indirect double-transpilation (`HIR` → Nim → C → LLVM/GCC). |
| **C# / NativeAOT** | Mature GC + value types + exceptions + SIMD + NativeAOT | Heavy `.NET` SDK dependency; large binaries; no `ESP32` / no-GC path. |

### 5.2 Summary Verdict on Option 3

* If **fast bring-up with built-in GC** were the sole priority, **Go** would win Option 3 handily.
* Once **peak Argon/tensor SIMD throughput** and **stretch `ESP32` / no-GC** enter the criteria, **C23** becomes the only viable transpiler — and because C23 still requires building the exact same memory manager and runtime as LLVM IR while losing direct control over LLVM attributes, wrap-around arithmetic, and `.ll` IR goldens, **direct LLVM IR (Option 4)** edges out C23 as the cleaner compiler target.

---

## 6. Option 4 — Direct `HIR` → Textual LLVM IR (`.ll`) *(Recommended Primary Path)*

Emitting **textual LLVM IR (`.ll`)** directly from Babble's structured `HIR` in pure Java and invoking external `clang` / `lld` (optionally `opt`) combines the zero-dependency architectural elegance of `BIP025`'s `WasmWriter` with LLVM's full optimization, SIMD, and multi-architecture ecosystem (`[LLVM-LANGREF]`, `[LLVM-VEC]`).

### 6.1 Pure-Java `.ll` Emitter vs. `libLLVM` FFM Bindings

* **Recommended interface:** Pure-Java textual `.ll` writer (`org.babblelang.llvm`) + external `clang`/`lld` process:
  * **Zero new Maven or JNI/FFM dependencies** in `babble.jar` (preserving `RuntimeBoundaryTestCase` and single-jar portability across OSes/JDKs).
  * **Human-readable IR goldens:** Just as `WatPrinter` feeds `BIP029` `wat` blocks in `.batest.md`, the `.ll` emitter feeds `ll` golden/`check` assertions directly, and `opt -passes=verify` acts as the exact analogue of `CheckClassAdapter` and `WasmVerifier` under `-Dbabble.verify=true`.
  * **Effortless cross-compilation:** Passing `--target=aarch64-linux-gnu`, `--target=x86_64-apple-darwin`, or `--target=riscv32-esp-elf` (using upstream LLVM for RISC-V or Espressif's LLVM fork `[ESP-LLVM]` / `[ESP-CLANG]` for Xtensa) requires zero changes to Babble's Java code.
  * *(Optional future enhancement:)* If compile latency ever becomes a bottleneck in interactive tooling, an optional JDK FFM bridge to `libLLVM` can consume the exact same internal IR model later without changing `.ll` semantics.

### 6.2 Lowering Babble Constructs to LLVM IR

| Babble Construct (`HIR`) | LLVM IR (`.ll`) Lowering | Parity & Performance Notes |
|---|---|---|
| **8 unboxed scalars (`byte`..`char`)** | `i8`, `i16`, `i32`, `i64`, `float`, `double`, `i1` (`i8` in structs/arrays), `i16` (zero-extended) | Integer `+`/`-`/`*` emit plain `add`/`sub`/`mul` **without `nsw`** for exact two's-complement wrap-around. Floored `//` and `mod` emit inline `sdiv`/`srem` + sign adjustment (simplified to `udiv`/`urem` or shifts when `BIP047` proves non-negative or power-of-two). |
| **`Double.compare` / `Float.compare`** | Small `alwaysinline` helper using `fcmp oeq`/`olt` + `bitcast double to i64` for `-0.0 < +0.0` and `NaN == NaN` | Bit-identical to `Operators.java` and `BIP025` `$f64_compare`; fast-path when `BIP047` / constant analysis knows finite non-zero operands. |
| **Nullable `T?`, unions, `any`** | `ptr` (null pointer for ref `T?` — zero wrapper); tagged/boxed `$BoxByte`..`$BoxDouble` structs (with global static singletons for `bool` and small cached `byte`/`int`/`char` `-128..127`) for boxed primitives | Matches `BIP025-D5` exact runtime type identity (`x is byte` vs. `x is int` vs. `x is char`). |
| **Compact Strings (`string`)** | `%BabbleString = type { %ObjHeader, i32 /*len*/, i32 /*hash*/, i8 /*coder: 0=Latin1, 1=UTF16*/, [0 x i8] /*flexible payload*/ }` | **JDK 9+ JEP 254 Compact Strings (`[JEP254]`):** 100% exact JVM/Wasm UTF-16 `length()`/`charAt()`/`substring()`/`hashCode()` parity while storing ASCII/Latin-1 strings at **1 byte/char** — halving RAM on `ESP32`, improving L1 cache density, and giving a zero-copy fast path for ASCII C FFI calls. |
| **`class`, `record`, `object`** | Flat LLVM structs `{ %ObjHeader, field0, field1, ... }` with unboxed primitive fields and direct `getelementptr` loads/stores | Babble classes are `final` (zero inheritance layout ambiguity). Unlike WasmGC (`BIP025-D11`), **`FbipReusePass` `RecordReuse` stays enabled**, reusing `unique` records in place! |
| **`interface` & `A & B` (`BIP022`)** | Closed-world `%TypeDesc` (pointed to from `%ObjHeader`) embedding an `i64` (or word-array) interface bitset + compact itables, with single-implementer devirtualization | Reuses the exact `BIP025-D7` closed-world bitset & itable algorithm; $O(1)$ `is` and single-mask `A & B` checks. |
| **`array of T` (`BIP020`)** | Unboxed `%IntArray`..`%CharArray` (`{ %ObjHeader, i32 len, ptr data }`) + covariant `%RefArray` (`{ %ObjHeader, ptr elem_type, i32 len, ptr data }`) | `BIP047` symbolic `0 <= i < arr.size()` elides bounds checks directly in `HIR` before `.ll` emission, unlocking LLVM vectorization. |
| **Closures & capture cells (`BIP034`)** | `{ %ObjHeader, ptr fn_ptr, captured_fields... }`; immutable `def` captures stored unboxed by value; mutable `var` captures use `%CellI32`..`%CellPtr` | Zero cell allocation on immutable `def` captures; direct static call when closure doesn't escape (`InlinePass` / devirtualization). |
| **`SelfTailCall` (`BIP024`)** | Lowered to a structured LLVM loop (`br label %entry_loop` with `phi` nodes) or `musttail call` | Guaranteed constant stack space on every target ISA, including `ESP32`. |
| **`match` (`BIP038`)** | LLVM `switch` instruction (lowered by LLVM to jump tables / binary search / bit-tests) + `%TypeDesc` tag checks | Direct mapping from `HirExpr.Match`. |
| **Exceptions (`BIP028`)** | **Uniform explicit error-return ABI** (`[P0709]`, `[SWIFT-EH]`, `[MIDORI]`): `nothrow` functions emit bare `T` return + `nounwind`; throwing functions return `{ T, ptr }` (or pass an `exn_out` pointer slot) with single-branch propagation on non-null exception | Zero overhead on `BIP016`/`BIP047`-proven `nothrow` hot loops; identical across Linux, macOS, Windows, and `ESP32` (no SysV DWARF vs. Win64 SEH split, zero `libunwind` or `.eh_frame` flash bloat!). |

### 6.3 Unlocking Implicit SIMD Auto-Vectorization via `BIP044` & `BIP047`

`BIP050` intentionally keeps SIMD **implicit** (deferring explicit SIMD vector types and kernel hooks cleanly to `BIP033`), because LLVM's **Loop Vectorizer** and **SLP Vectorizer** (`[LLVM-VEC]`) automatically generate `AVX2`/`AVX-512` (on `x86-64`) and `NEON`/`SVE` (on `ARM64`) whenever the IR supplies strong aliasing, exception, and range guarantees. Babble's existing static analyses supply *every single one* of those guarantees directly:

| Babble Static Fact | Source Pass | Emitted LLVM IR Metadata / Attribute | Vectorization & Optimization Payoff |
|---|---|---|---|
| **`pure` / `nothrow`** | `BIP016`, `EffectChecker` | `memory(none)` / `memory(read)` + `nounwind` + `willreturn` (`@TERMINATING`) | Allows LLVM to hoist/sink/vectorize calls inside loops and eliminates exception-check branches that otherwise block vectorization. |
| **`unique` & `mut` exclusivity** | `BIP007`, `BIP016`, `Reachability` | `noalias` parameter attributes & scoped `!alias.scope` / `!noalias` metadata | Eliminates runtime pointer-alias overlap checks between input/output arrays — the #1 blocker of C/C++ auto-vectorization! |
| **`frozen` & immutable `record`s** | `BIP007`, `BIP034`, `ModalKindTable` | `!invariant.load` + TBAA immutable flags | Lets LLVM hoist repeated field reads (`vec.x`, `vec.y`, `vec.z`) out of loops and pack `Vec3` math via the SLP Vectorizer. |
| **Scalar & array bounds** | `BIP047` `HirSccpPass` | `!range` metadata, `llvm.assume`, and pre-elided bounds checks | Removes trap branches inside array loops so the Loop Vectorizer sees a straight-line counted loop (`BIP031`). |
| **Fused & counted loops** | `BIP031`, `BIP042` `PipelineRewritePass` | Canonical induction variables + fused single-pass loops | Feeds clean strided loops straight into LLVM's vectorizer with zero intermediate `ArrayList` allocations. |

### 6.4 Lighter Compiler Infrastructure Alternatives (QBE & Cranelift)

Two smaller backends live in the same architectural family as LLVM IR:

* **QBE (`[QBE]`):** A ~10 KLOC C compiler backend consuming a clean textual SSA IL and targeting `x86-64`, `ARM64`, and `RISC-V 64` with blazing compile speed and ~70% of GCC/LLVM performance. *Why secondary to LLVM:* QBE intentionally omits SIMD auto-vectorization and has no `ESP32` (`RV32`/`Xtensa`) backend.
* **Cranelift (`[CRANELIFT]`):** Bytecode Alliance's fast Rust code generator (`x86-64`, `ARM64`, `RISC-V 64`, `s390x`), powering Wasmtime. *Why secondary to LLVM:* Designed as an in-process Rust library (requiring a native JNI/FFM wrapper from Java rather than a standalone textual `.ll` CLI), lacks full LLVM-grade loop auto-vectorization (`AVX-512`/advanced SLP), and does not target `ESP32` `Xtensa`/`RV32`.

---

## 7. Option 5 — Custom Pure-Java Native Backend (`x86-64` / `AArch64`)

Rolling a bespoke native backend in pure Java (`HIR` → SSA `LIR` → instruction selection → linear-scan or graph-coloring register allocator → machine-code encoder → `ELF`/`Mach-O`/`PE` object/executable writer) mirrors `WasmWriter`'s zero-dependency purity.

* **Pros:** Zero external toolchains (not even `clang`/`lld`), millisecond compile times, 100% control over calling conventions, safepoint stack maps (if building a precise moving GC), and unmatched compiler-engineering learning value.
* **Cons:**
  * **Combinatorial target explosion:** Supporting `x86-64` + `ARM64` + `AVX2`/`NEON` SIMD across Linux (`ELF` / SysV ABI), macOS (`Mach-O` / Apple ARM64 + ad-hoc code signing), and Windows (`PE` / Win64 ABI) — *plus* stretch `RISC-V 32` / `Xtensa` for `ESP32` — multiplies instruction encoders, calling conventions, relocation formats, and linker logic across 4 ISAs × 4 OS/ABI targets.
  * **Optimization ceiling:** Matching HotSpot C2 or LLVM on floating-point scheduling, register spilling, and loop/SLP vectorization requires multi-year backend engineering (instruction selection, peephole passes, loop unrolling, vector cost models).
  * **Still requires owning the entire native runtime & memory manager** (GC / Perceus RC / strings / collections / OS I/O).

**Verdict:** Fantastic as an optional future educational side-project targeting a *single* host platform (e.g., Linux `x86-64` or `AArch64` ELF), but impractical as Babble's primary backend under the `x86-64` + `ARM64` + SIMD + `ESP32` criteria.

---

## 8. Cross-Cutting Architecture: Phased Memory Management, Shared Portable Runtime & C FFI

### 8.1 Three-Stage Pluggable Memory Management (`Boehm` → `Perceus RC` → `Static No-GC`)

Memory management is the sharpest dividing line between managed-VM backends (Options 1–2, Go) and true native compilation (Options 3-C/C++, 4, 5). Rather than coupling Babble's LLVM emitter to a single memory manager — or stalling MVP bring-up for months to write a precise moving GC via LLVM `gc.statepoint` (`[LLVM-GC]`, `[MMTK]`) — `BIP050` proposes **one unified allocator/ownership lowering seam** that evolves cleanly across three stages:

```mermaid
flowchart LR
    S1["Stage 1 (MVP): Boehm GC\n(-gc boehm)\nlibgc drop-in GC_malloc;\nhandles cycles automatically;\nzero RC codegen; fast Argon bring-up"]
    S2["Stage 2 (Production): Perceus RC + ORC\n(-gc perceus)\nExact dup/drop at last use;\nzero-RC @BORROWED;\nzero-atomic unique + FBIP reuse;\nModalKindTable skips cycle collector\non acyclic types"]
    S3["Stage 3 (Stretch ESP32): Static No-GC\n(-gc none)\nCompile-time NoGcChecker rejects\nshared/cyclic heap escapes;\nunique deterministic free or\nstack/static buffers in ~320 KB SRAM"]

    S1 -->|"same HIR ownership hooks\n(Move / Freeze / RecordReuse /\nunique / @BORROWED)"| S2
    S2 -->|"disable shared/cyclic heap\n& drop cycle collector"| S3
```

1. **Stage 1 — Boehm-Demers-Weiser GC (`-gc boehm`, `[BOEHM-GC]`):**
   * `babble_alloc(size, type_desc)` delegates directly to `GC_malloc` / `GC_malloc_atomic` (for pointer-free primitive arrays and Compact String buffers!).
   * Zero LLVM `gc.statepoint` stack-map complexity, zero refcount emission, and arbitrary cyclic mutable `class`/`list`/`map` graphs work on day one — letting `BIP050-P1`–`P2` reach full Portable Core `.batest.md` parity and byte-identical Argon quickly.
   * Trade-offs: stop-the-world pauses, ~2× heap headroom, and unsuitable for 320 KB `ESP32` SRAM.

2. **Stage 2 — Perceus Reference Counting + ORC Cycle Collector (`-gc perceus`, `[PERCEUS]`, `[LEAN-RC]`, `[NIM-MM]`, `[BACON-RAJAN]`):**
   * **Perceus** (Reinking et al., PLDI 2021, powering Koka and Lean 4) turns reference counting from a slow, leaky fallback into a competitive, pause-free memory manager — and **Babble already computes almost every static analysis Perceus relies on**:
     * **Exact last-use drops:** The emitter inserts `dup` only when a value remains live after a use, and `drop` at the exact last use (not lexical scope end), minimizing peak live RAM.
     * **Zero-RC `@BORROWED` paths:** Parameters and locals inferred as `@BORROWED` (`BIP016`) pass raw pointers with **zero `inc` and zero `dec`** — eliminating RC traffic across helper calls and tight loops.
     * **`unique` fast-path & `FbipReusePass` (`O10`):** Statically `unique` values (`BIP007`/`BIP016`) have refcount `1` by invariant — freeing is a direct `free()` with zero atomic check, and `HirExpr.RecordReuse` reuses dead slots in place with zero allocator traffic (plus dynamic `if (rc == 1) reuse` fallback where helpful).
     * **Non-atomic RC by default, atomics only on `Send`/`Sync` (`BIP043`):** Thread-local objects use plain non-atomic `rc++`/`rc--`; only objects statically crossing threads require atomic RC.
     * **Targeted cycle collection (`ModalKindTable` + Bacon–Rajan / Nim ORC `[NIM-ORC]`):** Pure `record`s, `string`s, primitive arrays, and all `ModalKindTable`-certified acyclic types **never enter the cycle collector** (zero cycle-collector overhead!). Only potentially-cyclic mutable `class`/`list`/`map`/`any` containers register potential roots in a lightweight trial-deletion cycle collector.

3. **Stage 3 (Stretch) — Static No-GC Subset for `ESP32` (`-gc none`):**
   * Because Stage 2 already lowers `unique` values to deterministic last-use drops and `@BORROWED` values to zero-RC borrows, adding a compile-time **`NoGcChecker`** (mirroring `WasmPortabilityChecker`) creates a clean **GC-free Babble dialect** along a continuous spectrum:
     * **Level A (Deterministic Heap — `unique` + acyclic only):** Allows `unique` heap allocations (freed deterministically at last use with zero RC header and zero cycle collector) + `@BORROWED` views + unboxed stack scalars and SROA-eliminated `record`s (`ScalarReplacePass`).
     * **Level B (Strict Zero-Heap — `ESP32` Real-Time / ISR-safe):** Also forbids dynamic `malloc`/`free`, allowing only unboxed scalars, stack/SROA `record`s, fixed-size static buffers, `range` counted loops, `match`, and `nothrow` functions — fitting comfortably inside an `ESP32-C3`/`C6`/`S3`'s ~320–512 KB SRAM (`[ESP-IDF]`, `[ESP-IDF-C3]`).

*(Alternative considered: **Precise moving/nursery GC via LLVM `gc.statepoint` + MMTk** (`[LLVM-GC]`, `[MMTK]`). Offers HotSpot-like bump-pointer nursery allocation throughput, but adds substantial LLVM `gc.statepoint` / safepoint lowering complexity and shares zero runtime machinery with a deterministic zero-GC `ESP32` subset. Because `ScalarReplacePass` (`O9`), `FbipReusePass` (`O10`), and `PipelineRewritePass` (`O12`) already eliminate the vast majority of short-lived allocations in `HIR`, Perceus RC + ORC delivers a dramatically better simplicity-to-performance-to-footprint ratio for Babble.)*

### 8.2 Generalizing `BIP025`'s Portable Core & Sharing Babble-Written Collections

One hard-won lesson from `BIP025` is avoiding duplicated collection/string runtimes across every backend:

1. **Generalize `WasmPortabilityChecker` → `PortabilityChecker`:** Move [`WasmPortabilityChecker`](../../src/main/java/org/babblelang/wasm/WasmPortabilityChecker.java) into a target-neutral analysis helper parameterized by `CompilationTarget` (`WASM_JS`, `WASM_BARE`, `NATIVE`, `NATIVE_NOGC`), sharing the portable core allowlists, [`src/main/java/org/babblelang/axioms/builtins.ba`](../../src/main/java/org/babblelang/axioms/builtins.ba), and `BIP025-D12`'s portable `Appendable` (`STDOUT`/`STDERR`/`to:`) contract verbatim.
2. **Share Babble-written core collections & ranges:** Instead of rewriting `list`, `set`, `sortedset`, `map`, `sortedmap`, `entry`, and `range` in C, compile shared Babble prelude modules through the exact same `HIR` → `.ll` pipeline (tree-shaken per program!).
3. **Keep the C native runtime tiny (~1–2 KLOC):** Only low-level primitives that Babble cannot express live in `libbabble_rt.a`:
   * Memory manager shim (`boehm` / `perceus` + ORC / `none`),
   * Compact String low-level UTF-8/UTF-16 conversion, Unicode case tables (optional on `ESP32` via ASCII-only build flag), and `Double.toString` / `Double.parseDouble` (exact Java formatting via Ryu/Dragonbox),
   * OS entry shim (`main(argc, argv)` → `args` list, `STDOUT`/`STDERR` writers, exit status, panic/error-line formatting).

### 8.3 Zero-Grammar-Change C FFI via `axiom`

Following `BIP025-D9` (`axiom wasm.<mod>.<name>: fn ...`), native host interop reuses `BIP019`/`BIP030` structured `axiom` declarations with **zero changes to `Babble.g4`**:

```babble
;; Calling C math, POSIX, or ESP-IDF hardware functions on -target native
axiom native.c.sin: fn nothrow (x: double): double
axiom native.c.puts: fn io nothrow (s: string): int
axiom native.c.gpio_set_level: fn io nothrow (gpio: int, level: int): int
```

* Emits an LLVM `declare` external symbol (e.g., `declare double @sin(double) nounwind`), with automatic null-terminated UTF-8 staging for `string` parameters (zero-copy fast path for ASCII Compact Strings!).
* Preserves Babble's full `BIP016` pure-by-default effect discipline (`io`, `mut`, `nothrow`) and `BIP030` nullability checking so `HIR` optimizations remain 100% sound across C calls.
* Ergonomic `std/` modules (`std/math`, `std/io`, `std/esp32`) can wrap raw `axiom native.c.*` declarations cleanly once the module search path (`BIP005-D5`) lands.

---

## 9. Master Comparison Matrix, CLI & Verification Strategy

### 9.1 Five-Option Evaluation Matrix

| Criterion | **Opt 1: JVM + GraalVM Native Image** | **Opt 2: Wasm 3.0 + Wasmtime AOT** | **Opt 3a: Transpile → Go** | **Opt 3b: Transpile → C23 / C++23** | **Opt 4: `HIR` → LLVM IR (`.ll`) *(Rec.)*** | **Opt 5: Pure-Java Custom Backend** |
|---|---|---|---|---|---|---|
| **Cold start** | ~10–30 ms | **<1 ms** | ~1–3 ms | **<1 ms** | **<1 ms** | **<1 ms** |
| **Standalone binary size** | 15–40 MB | 4–8 MB | 2–5 MB | **<500 KB–2 MB** | **<500 KB–2 MB** | **<200 KB** |
| **Peak throughput (Argon / `BIP033`)** | High (Oracle PGO); Medium-High (CE) | Medium (Cranelift FP; no `RecordReuse`) | Medium (weak FP/SIMD opt) | **Very High** (Clang/GCC) | **Highest** (LLVM + `BIP044`/`BIP047` attrs) | Low–Medium (years to tune) |
| **`x86-64` & `ARM64` support** | Full | Full | Full | Full | **Full** | High manual effort per ISA |
| **SIMD auto-vectorization** | Good (Graal) | Limited (128-bit Wasm SIMD) | Weak | **Excellent** (AVX2/512, NEON/SVE) | **Best** (`noalias`/`!range`/`!invariant.load`) | Prohibitive to hand-build |
| **Stretch `ESP32` + no-GC subset** | Impossible | Impossible (`Wasmtime`); tight/GC-only (`WAMR`) | No (mainline); GC-only (`TinyGo`) | **Strong** (ESP-IDF GCC/Clang) | **Strong** (RV32 + Espressif LLVM Xtensa) | Prohibitive (4 ISAs) |
| **Cross-compilation** | Hard (host-matched OS/arch) | **Trivial** (`--target`) | **Trivial** (`GOOS`/`GOARCH`) | Good (`zig cc` / Clang sysroots) | Good (`clang --target` / `zig cc`) | **Trivial** (all in Java) |
| **Compile speed** | Very slow (30–90 s, high RAM) | Fast (~1–2 s) | **Very fast (<1 s)** | Medium (C fast, C++ slower) | Fast–Medium (LLVM `-O2`/`-O3`) | **Instant (ms)** |
| **Java (`java.*`) interop** | **Full** (with metadata) | None (Portable Core) | None (Portable Core) | None (Portable Core) | None (Portable Core + C FFI) | None (Portable Core + C FFI) |
| **Memory management effort** | **Zero** (SubstrateVM GC) | **Zero** (Wasmtime GC) | **Zero** (Go GC) | Medium–High (Boehm → Perceus → no-GC) | Medium–High (Boehm → Perceus → no-GC) | Very High (custom GC + stack maps) |
| **External toolchain needed** | GraalVM JDK | `wasmtime` + Rust stub | Go toolchain | `clang`/`gcc`/`zig cc` | `clang`/`lld` (+ `libgc` in Stage 1) | **Zero** |
| **`BIP044`/`BIP047` exploitation** | Erased at bytecode wall | Partial (immutable fields, BCE) | Partial (`RecordReuse`, BCE) | High | **Maximum** (direct IR attributes) | Maximum (at high cost) |
| **Engineering & maintenance cost** | **Lowest** | **Very Low** | Low–Medium | Medium | Medium–High | **Very High** |

### 9.2 Command-Line Interface & Debugging Switches

Aligned with [`CompilationTarget`](../../src/main/java/org/babblelang/analysis/CompilationTarget.java) and `babblec` (`BIP006`, `BIP025`, `BIP018-P1`):

```bash
# Compile a portable Babble program to a host native executable (default -O1 / -O2)
java -jar target/babble-1.0-SNAPSHOT.jar -compile -target native main.ba -o app [-O0|-O1|-O2]

# Cross-compile for ARM64 Linux or ESP32-C3 (RISC-V) with static no-GC subset
java -jar target/babble-1.0-SNAPSHOT.jar -compile -target native \
    -triple aarch64-unknown-linux-gnu -gc perceus -O2 main.ba -o app-arm64
java -jar target/babble-1.0-SNAPSHOT.jar -compile -target native \
    -triple riscv32-esp-elf -gc none -O2 firmware.ba -o firmware.o

# Debugging & verification switches (mirroring babble.dumpIr / babble.dumpWasm / babble.verify)
-Dbabble.dumpIr=ll         # prints textual LLVM IR (.ll) to stderr (also feeds BIP029 `ll` goldens)
-Dbabble.verify=true       # validates emitted .ll via `opt -passes=verify` before codegen
```

### 9.3 Verification, Differential Testing & Acceptance Benchmark

1. **IR Structural Validation (`babble.verify=true`):** Every emitted `.ll` module passes LLVM's `opt -passes=verify` (matching `CheckClassAdapter` and `WasmVerifier`).
2. **`.batest.md` Multi-Mode Parity & `ll` Goldens (`BIP029`):**
   * Portable specs (classified by the generalized `PortabilityChecker`) run on native alongside `interpret`, JVM `-O0`/`-O1`/`-O2`, and Wasm `-O1`/`-O2`, asserting identical `stdout`, `stderr`, return values, and error messages.
   * Compiler specs under `src/test/batest/compiler/` can carry `ll` golden/`check` blocks verifying `nounwind` on `nothrow`, `noalias` on `unique`, `!invariant.load` on `frozen`, `switch` jump tables, Compact String layout, and elided bounds checks.
   * CI runs inside [`src/tools/Containerfile.ci`](../../src/tools/Containerfile.ci) extended with `clang`/`lld`/`libgc` (gracefully skipped locally if `clang` is absent, matching `BIP025-D10`'s `node` policy).
3. **Flagship End-to-End Acceptance Milestone — Argon Ray Tracer:**
   ```bash
   java -jar target/babble-1.0-SNAPSHOT.jar -compile -target native -O2 \
       examples/raytracer/raytracer_ppm.ba -o target/argon-native
   ./target/argon-native > target/argon-native.ppm
   cmp examples/raytracer/assets/scene.ppm target/argon-native.ppm   # byte-for-byte identical!
   ```
   Tracked in `org.babblelang.bench.Benchmarks` comparing cold-start time, binary size, peak RSS, and render throughput across `interpret`, JVM `-O2` (HotSpot C2), Wasm `-O2` (V8), and Native `-O2` (`x86-64` and `ARM64`).

---

## 10. Open Questions (`BIP050-Q1`–`Q7`) & Tentative Candidate Phases (`BIP050-P1`–`P5`)

### 10.1 Open Questions

* **`BIP050-Q1` (Commit directly to LLVM IR vs. comparative benchmark spike first):** Should `BIP050-P1` proceed straight into the pure-Java `HIR` → `.ll` emitter, or first run a short time-boxed spike benchmarking hand-lowered/prototype `examples/raytracer/raytracer_ppm.ba` across **LLVM `.ll`**, **Wasmtime AOT**, and **Go/C23** to confirm empirical speedups against HotSpot C2?
* **`BIP050-Q2` (Minimum LLVM version & linker packaging):** Which minimum LLVM/`clang` major version should Babble target (e.g., LLVM 18+ with opaque `ptr` types exclusively), and should `zig cc` be supported as an optional drop-in cross-compiling driver alongside system `clang`/`lld`?
* **`BIP050-Q3` (C FFI axiom namespace & buffer marshaling):** Should native C FFI use `axiom native.c.<sym>: fn ...` (parallel to `axiom wasm.<mod>.<name>`) or shorter `axiom c.<sym>: fn ...`? How should raw C pointers/buffers (`const char*`, `uint8_t*`) map onto `string`, `array of byte`, or an opaque `native.Ptr` handle without breaking `BIP044` memory safety?
* **`BIP050-Q4` (Boehm GC retention vs. retirement after Perceus RC lands):** Once `-gc perceus` (`BIP050-P4`) reaches full `.batest.md` parity and beats Boehm on pause latency and RSS, should `-gc boehm` remain as a fallback/comparison flag or be retired to shrink maintenance surface?
* **`BIP050-Q5` (Exact boundaries of the `-gc none` / `ESP32` subset):** Should `-gc none` support two sub-profiles — deterministic `unique` `malloc`/`free` (Level A) *and* strict zero-heap stack/static-buffer mode (Level B) — and how should runtime traps (out-of-bounds, division by zero, `assert`) behave on bare-metal `ESP32` (panic/abort callback vs. error-return)?
* **`BIP050-Q6` (`BIP043` structured parallelism runtime on native):** When `BIP043` (`parallel (...)`, `Send`/`Sync`, `@THREADSAFE`) lands, should the native runtime back it with a lightweight POSIX/`pthreads` work-stealing pool and conditional atomic RC (atomic only for `Send`/`Sync` types, non-atomic for thread-local values)?
* **`BIP050-Q7` (Optional GraalVM Native Image mode for JVM-interop users):** Independently of the LLVM native backend, is a lightweight `babblec -target jvm-native` (`noIndy` + auto-emitted `reachability-metadata.json` + static `babble/$Launcher`) worth building for users who want standalone binaries of `java.*`-dependent programs like `examples/raytracer/raytracer_jvm.ba`?

### 10.2 Tentative Candidate Phases (`BIP050-P1`–`P5`)

Exact scope and ordering follow settlement of `BIP050-Q1`–`Q7`:

* **`BIP050-P1` — Target-Neutral Portability, Pure-Java LLVM `.ll` Emitter & Core MVP (Boehm GC):**
  Generalize `WasmPortabilityChecker` → shared `PortabilityChecker`, add `CompilationTarget.NATIVE`, implement `org.babblelang.llvm` (pure-Java textual `.ll` emitter, `BIP029` `ll` golden plumbing, `opt -passes=verify` verification), build the minimal C runtime shim (`libbabble_rt.a` + Boehm GC `-gc boehm`), and lower scalars, wrap-around/floored arithmetic, `Double.compare`, control flow, closures, `BIP024` `SelfTailCall`, and the uniform explicit error-return `BIP028` exception ABI.
* **`BIP050-P2` — Full Portable Core Lowering, Compact Strings & Flagship Argon Milestone:**
  Lower `class`, `record` (with `FbipReusePass` `RecordReuse` enabled!), `object`, `interface` bitsets/itables (`BIP025-D7`), `array of T` (unboxed primitive + covariant `RefArray`), **Compact Strings** (Latin-1/UTF-16), shared Babble-written core collections & `BIP031` ranges, `BIP038` `match`, `BIP040` `init`, and multi-module static linking. Deliver byte-identical `examples/raytracer/assets/scene.ppm` via `raytracer_ppm.ba` on both `x86-64` and `ARM64` and benchmark against HotSpot C2 `-O2` and Wasm V8 `-O2`.
* **`BIP050-P3` — `BIP044`/`BIP047` Auto-Vectorization Tuning, C FFI Axioms & CI Parity:**
  Emit `memory(none)`/`nounwind`/`willreturn`/`noalias`/`!invariant.load`/`!range`/`llvm.assume` attributes to unlock LLVM Loop & SLP auto-vectorization (`AVX2`/`AVX-512`, `NEON`/`SVE`), implement zero-grammar-change `axiom native.c.<sym>` C FFI with `BIP016`/`BIP030` checking, wire native execution into `.batest.md`, `-crib`, and `Containerfile.ci` CI parity, and add canonical `ll` goldens.
* **`BIP050-P4` — Perceus Reference Counting + ORC Cycle Collector (`-gc perceus`):**
  Replace Boehm GC as the default native memory manager with an ownership-driven Perceus `dup`/`drop`/in-place-reuse pass exploiting `unique`, `@BORROWED`, `frozen`, and `FbipReusePass`, paired with a Bacon–Rajan / Nim-ORC trial-deletion cycle collector restricted strictly to potentially-cyclic types (`ModalKindTable` skips acyclic types). Verify zero leaks and measure latency/RSS/throughput gains.
* **`BIP050-P5` *(Stretch)* — Static No-GC Subset (`-gc none`) & `ESP32` Proof of Concept:**
  Implement compile-time `NoGcChecker` (`-gc none`) enforcing deterministic `unique`/stack-only ownership with zero GC and zero cycle collector, add an ASCII-only tiny-footprint runtime build flag, and compile + run a pure-Babble demo on `ESP32-C3`/`C6` (`riscv32-esp-elf`) and/or `ESP32`/`S3` (Espressif LLVM `Xtensa` + ESP-IDF) within kilobyte-scale SRAM.

---

## 11. References

### Memory Management (Perceus, Reference Counting, Cycle Collection, GC)

* **`[PERCEUS]`** A. Reinking, N. Xie, L. de Moura, D. Leijen, *Perceus: Garbage Free Reference Counting with Reuse* (PLDI 2021; extended technical report, Microsoft Research): <https://www.microsoft.com/en-us/research/publication/perceus-garbage-free-reference-counting-with-reuse/>
* **`[LEAN-RC]`** S. Ullrich, L. de Moura, *Counting Immutable Beans: Reference Counting Optimized for Purely Functional Programming* (IFL 2019 / Lean 4): <https://arxiv.org/abs/1908.05647>
* **`[NIM-MM]`** Nim Documentation, *Nim's Memory Management (ARC/ORC)*: <https://nim-lang.org/docs/mm.html>
* **`[NIM-ORC]`** A. Rumpf, *Introduction to ARC/ORC in Nim* (Nim Blog, 2020): <https://nim-lang.org/blog/2020/10/15/introduction-to-arc-orc-in-nim.html>
* **`[BACON-RAJAN]`** D. F. Bacon, V. T. Rajan, *Concurrent Cycle Collection in Reference Counted Systems* (ECOOP 2001, Springer LNCS 2072): <https://doi.org/10.1007/3-540-45337-7_12>
* **`[BOEHM-GC]`** H.-J. Boehm et al., *A Garbage Collector for C and C++ (Boehm-Demers-Weiser GC)*: <https://www.hboehm.info/gc/> and <https://github.com/bdwgc/bdwgc>
* **`[MMTK]`** Memory Management Toolkit (MMTk): <https://www.mmtk.io/>
* **`[GO-GC]`** The Go Programming Language, *A Guide to the Go Garbage Collector*: <https://go.dev/doc/gc-guide>

### Compiler Backends, Vectorization, Strings & Error-Return ABIs

* **`[LLVM-LANGREF]`** LLVM Project, *LLVM Language Reference Manual*: <https://llvm.org/docs/LangRef.html>
* **`[LLVM-VEC]`** LLVM Project, *Auto-Vectorization in LLVM (Loop Vectorizer & SLP Vectorizer)*: <https://llvm.org/docs/Vectorizers.html>
* **`[LLVM-GC]`** LLVM Project, *Garbage Collection with LLVM (`gc.statepoint`)*: <https://llvm.org/docs/GarbageCollection.html>
* **`[QBE]`** Q. Carbonneaux, *QBE — Compiler Backend*: <https://c9x.me/compile/>
* **`[CRANELIFT]`** Bytecode Alliance, *Cranelift Code Generator*: <https://cranelift.dev/>
* **`[P0709]`** H. Sutter, *P0709R4: Zero-overhead deterministic exceptions: Throwing values* (WG21, 2019): <https://www.open-std.org/jtc1/sc22/wg21/docs/papers/2019/p0709r4.pdf>
* **`[SWIFT-EH]`** Swift Project, *Error Handling Rationale and Proposal*: <https://github.com/swiftlang/swift/blob/main/docs/ErrorHandlingRationale.md>
* **`[MIDORI]`** J. Duffy, *The Error Model* (Midori systems-language retrospective, 2016): <https://joeduffyblog.com/2016/02/07/the-error-model/>
* **`[JEP254]`** OpenJDK, *JEP 254: Compact Strings*: <https://openjdk.org/jeps/254>
* **`[ZIG]`** Zig Software Foundation, *Zig Programming Language & Cross-Compilation Toolchain*: <https://ziglang.org/>

### GraalVM Native Image, WebAssembly → Native AOT & Embedded `ESP32`

* **`[GRAAL-NI]`** GraalVM Reference Manual, *Native Image*: <https://www.graalvm.org/latest/reference-manual/native-image/>
* **`[GRAAL-META]`** GraalVM Reference Manual, *Reachability Metadata (`reachability-metadata.json`)*: <https://www.graalvm.org/latest/reference-manual/native-image/metadata/>
* **`[GRAAL-DYN]`** GraalVM Reference Manual, *Dynamic Features of Java (`invokedynamic`, reflection, proxies)*: <https://www.graalvm.org/latest/reference-manual/native-image/dynamic-features/>
* **`[WT-GC]`** Bytecode Alliance, *GC and Exceptions in Wasmtime* (2026): <https://bytecodealliance.org/articles/wasmtime-gc>
* **`[WT-EH]`** Bytecode Alliance, *Exceptions in Cranelift and Wasmtime* (2025): <https://bytecodealliance.org/articles/wasmtime-exceptions>
* **`[WT-DOCS]`** Bytecode Alliance, *Wasmtime Documentation*: <https://docs.wasmtime.dev/>
* **`[WAMR]`** WebAssembly Micro Runtime (WAMR / `wamrc`): <https://github.com/wasm-micro-runtime/wasm-micro-runtime>
* **`[WASMER]`** Wasmer Documentation (`wasmer create-exe`): <https://docs.wasmer.io/>
* **`[WASM2C]`** WebAssembly Binary Toolkit (`wasm2c`): <https://github.com/WebAssembly/wabt/tree/main/wasm2c>
* **`[NODE-SEA]`** Node.js Documentation, *Single Executable Applications*: <https://nodejs.org/api/single-executable-applications.html>
* **`[TINYGO]`** TinyGo, *Go Compiler for Microcontrollers and WebAssembly*: <https://tinygo.org/>
* **`[ESP-LLVM]`** Espressif Systems, *LLVM Project Fork with Xtensa Support*: <https://github.com/espressif/llvm-project>
* **`[ESP-CLANG]`** Espressif Toolchain Docs, *Building ESP-IDF Applications with Clang/LLVM*: <https://github.com/espressif/esp-toolchain-docs/blob/main/clang/esp-idf-app-clang-build.md>
* **`[ESP-IDF]`** Espressif Systems, *ESP-IDF Programming Guide (ESP32)*: <https://docs.espressif.com/projects/esp-idf/en/stable/esp32/>
* **`[ESP-IDF-C3]`** Espressif Systems, *ESP-IDF Programming Guide (ESP32-C3 RISC-V)*: <https://docs.espressif.com/projects/esp-idf/en/stable/esp32c3/>

### Internal Babble BIPs

* [`BIP001`](bip001_bytecode-compiler.md) · [`BIP002`](bip002_object-model.md) · [`BIP006`](bip006_module-sources-and-aot.md) · [`BIP007`](bip007_effects.md) · [`BIP011`](bip011_core-types.md) · [`BIP014`](bip014_optimization-passes.md) · [`BIP016`](bip016_consolidating-effect-annotations.md) · [`BIP018`](bip018_tracking-java-improvements.md) · [`BIP020`](bip020_array-types.md) · [`BIP022`](bip022_intersection-types.md) · [`BIP024`](bip024_tail-calls.md) · [`BIP025`](bip025_compile-to-wasm.md) · [`BIP028`](bip028_exception-handling.md) · [`BIP029`](bip029_batest-v2-and-ir-goldens.md) · [`BIP031`](bip031_ranges.md) · [`BIP033`](bip033_tensors.md) · [`BIP034`](bip034_immutable-def-and-mutable-var.md) · [`BIP038`](bip038_pattern-matching.md) · [`BIP039`](bip039_mir-deorbitation.md) · [`BIP040`](bip040_constructors.md) · [`BIP041`](bip041_crib-server.md) · [`BIP042`](bip042_egraph-pipeline-rewrites.md) · [`BIP043`](bip043_parallelism.md) · [`BIP044`](bip044_babble-hierarchies.md) · [`BIP045`](bip045_the-optimization-zoo.md) · [`BIP047`](bip047_scalar-bounds.md)
