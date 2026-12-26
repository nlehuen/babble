# BIP051: Standard Library (`std/...`) and Module Search Path (`babble.path`)

|                |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                    |
|----------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**        | 051                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                |
| **Date**       | 2026-11-30                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |
| **Status**     | Implemented (`BIP051-D1`–`BIP051-D25` settled; `BIP051-I0`–`BIP051-I6` implemented; `std/parallel` tracks [BIP043](bip043_parallelism.md))                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |
| **Depends on** | Modules ([bip005_modules.md](bip005_modules.md) `BIP005-D5`), `ModuleSource` & `babblec` AOT ([bip006_module-sources-and-aot.md](bip006_module-sources-and-aot.md)), function effects, ownership & `unique`/`frozen` ([bip007_effects.md](../06-archived/bip007_effects.md), [bip016_consolidating-effect-annotations.md](../06-archived/bip016_consolidating-effect-annotations.md), [bip017_higher-order-function-effects.md](bip017_higher-order-function-effects.md)), static typing, core types & arrays ([bip008_static-typing.md](bip008_static-typing.md), [bip011_core-types.md](bip011_core-types.md), [bip020_array-types.md](bip020_array-types.md), [bip021_optional-variadic-overloaded-arguments.md](bip021_optional-variadic-overloaded-arguments.md), [bip022_intersection-types.md](bip022_intersection-types.md), [bip023_type-aliases.md](bip023_type-aliases.md)), iterators & ranges ([bip013_iterators.md](bip013_iterators.md), [bip031_ranges.md](bip031_ranges.md)), curated axioms ([bip019_refactoring-axioms.md](bip019_refactoring-axioms.md), [bip030_axiom-nullability-and-inferred-effects.md](bip030_axiom-nullability-and-inferred-effects.md)), WebAssembly 3.0 backend & `CompilationTarget` ([bip025_compile-to-wasm.md](bip025_compile-to-wasm.md)), exception handling ([bip028_exception-handling.md](bip028_exception-handling.md)), immutable `def` / mutable `var` ([bip034_immutable-def-and-mutable-var.md](bip034_immutable-def-and-mutable-var.md)), pattern matching ([bip038_pattern-matching.md](bip038_pattern-matching.md)), constructors ([bip040_constructors.md](bip040_constructors.md)), E-graph pipeline rewrites ([bip042_egraph-pipeline-rewrites.md](bip042_egraph-pipeline-rewrites.md)), Babble hierarchies ([bip044_babble-hierarchies.md](../05-reference/bip044_babble-hierarchies.md)), and scalar bounds ([bip047_scalar-bounds.md](bip047_scalar-bounds.md)) |
| **Unblocks**   | `std/parallel` ([bip043_parallelism.md](bip043_parallelism.md)), `std/ffi/c` (generalizing `BIP018-P2`'s `std/foreign` and `BIP050-P3`'s `axiom native.c.<sym>`), `BIP042-Q11` `std/func` pipeline lifting (landed in `BIP051-I3`), canonical `std/...` stack-trace attribution ([bip062_diagnostics-stack-traces-and-debug-info.md](bip062_diagnostics-stack-traces-and-debug-info.md), superseding archived [BIP049](../06-archived/bip049_debug-info-stack-traces-and-diagnostics.md)), shared Babble-written core collections & Perceus/no-GC runtime hooks for future [BIP050](../01-drafts/bip050_compiling-to-native.md) native compilation (`BIP050-P2`, `BIP050-P4`, `BIP050-P5`), and (deferred to the backlog until Wasm module-level IR caching lands, see §10.1) retiring WebAssembly's 2,934-line hand-emitted collection runtime                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                    |
| **Scope**      | A small, self-contained, strictly layered standard library (`std/...`) across 11 modules (`std/atoms`, `std/math`, `std/text`, `std/collections`, `std/func`, `std/ffi` with `c`/`jvm`/`js`/`wasi` submodules, `std/sys`, `std/time`, `std/io`, `std/net`, and `std/parallel`), designed for portability across JVM, WebAssembly 3.0 (`wasm-js`, `wasm-bare`, future `wasm-wasi`), and future Perceus + cycle-GC native backends; static compile-time target-overlay resolution and contract verification; `babble.path` (`-I`) search and stdlib override support; hybrid capability-interface + ambient-default I/O; tiered error handling; and unified `std/func` `BIP042` E-graph pipeline fusion                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                              |

---

## 1. Summary, Vision & Motivation

### 1.1 Why Babble Needs a Standard Library Now

Babble has grown from a JVM-only scripting language into a statically typed, effect-checked, multi-target compiled language targeting the JVM and WebAssembly 3.0 (`WasmGC`), with structured parallelism ([BIP043](bip043_parallelism.md)), tensors ([BIP033](bip033_tensors.md)), JDK FFM interop ([BIP018](../03-in-progress/bip018_tracking-java-improvements.md)), and standalone native compilation via `cosmoc++` / Cosmopolitan APE & 2×3 capability smart pointers ([BIP050](../01-drafts/bip050_compiling-to-native.md)) on the horizon. Without a portable standard library, concrete friction has accumulated across the repository:

1. **Every portable application re-implements basic math and utilities by hand:**
   `examples/raytracer/core/math.ba` originally implemented its own `pi`, `abs`, `min`, `max`, `clamp`, `floor`, Newton-Raphson `sqrt`, and Taylor-series `sin`/`cos`/`tan` in 138 lines of pure Babble simply because `java.lang.Math` is JVM-only and Babble had no `std/math`.
2. **Backend emitters duplicate thousands of lines of collection code:**
   On the JVM, `list`, `set`, `sortedset`, `map`, and `sortedmap` map zero-wrapper onto `java.util.*` ([BIP011](bip011_core-types.md)). On WebAssembly 3.0, however, the backend currently hand-emits **2,934 lines** of raw WasmGC instructions across [`WasmListOpsGen.java`](../../../babble-backend-wasm/src/main/java/org/babblelang/runtime/wasm/WasmListOpsGen.java) (894 LOC), [`WasmMapSetOpsGen.java`](../../../babble-backend-wasm/src/main/java/org/babblelang/runtime/wasm/WasmMapSetOpsGen.java) (1,019 LOC), and [`WasmCollectionOpsGen.java`](../../../babble-backend-wasm/src/main/java/org/babblelang/runtime/wasm/WasmCollectionOpsGen.java) (1,021 LOC). Adding a third backend (e.g., native or linear-memory Wasm) would force writing hash tables and balanced trees a third time unless portable implementations live once in pure Babble.
3. **Downstream BIPs already assume `std/...` exists:**
   - [BIP005](bip005_modules.md) (`BIP005-D5`) reserved the `std/...` prefix and deferred a `babble.path` search path.
   - [BIP018](../03-in-progress/bip018_tracking-java-improvements.md) (`BIP018-P2`) planned target-gated `std/foreign` for lifetime-checked FFM arenas.
   - [BIP042](bip042_egraph-pipeline-rewrites.md) built an 11-op `PIPE_*` E-graph pipeline fusion engine at `-O2` with an explicit lifting seam ready for `std/func` combinators.
   - [BIP043](bip043_parallelism.md) specifies `std/parallel` data-parallel combinators (`map`, `filter`, `reduce`, `fill`, `mapInPlace`, `forEachMut`).
   - [BIP050](../01-drafts/bip050_compiling-to-native.md) (Draft) designs native `cosmoc++` APE compilation (`CompilationTarget.NATIVE`, `BIP050-P1`), 2×3 capability smart pointers, negative-offset `mut shared` cycle collection & shared Babble-written core collections (`BIP050-P2`), OS-neutral `.native.ba` overlays & `axiom native.c.<sym>` / `cosmo_dltramp` C FFI (`BIP050-P3`), dual-arch SIMD tuning (`BIP050-P4`), and stretch no-GC `ESP32` embedded targets (`-gc none`, `BIP050-P5`).
4. **No portable boundary for system, I/O, networking, or foreign interfaces:**
   Today, reading a file, measuring elapsed time, reading environment variables, or talking to a host API forces users directly onto `java.nio.*` / `java.net.*` (breaking WebAssembly) or bespoke `axiom wasm.*` declarations (breaking the JVM).

### 1.2 Guiding Principles

1. **Small and self-contained:** Babble's `std` is *not* a "batteries-included" framework dump (no ORM, XML parser, GUI toolkit, or legacy crypto). It ships only the small set of orthogonal primitives and data structures needed to write real, portable programs across every backend, with zero new Maven runtime dependencies (`java.base`-only preserved on JVM, `RuntimeBoundaryTestCase` intact).
2. **Strictly layered and acyclic:** Every module sits in one of four dependency layers (`Layer 0` through `Layer 3`) with zero cycles. Pure modules (`Layers 0–1`) carry zero host assumptions and run everywhere — including zero-import `wasm-bare`.
3. **Host-zero-cost where appropriate, single-source pure Babble elsewhere:** Core JVM identity (`BIP011` `java.util.*`, `java.lang.String`, `java.lang.Math`) stays zero-wrapper through statically resolved target overlays, while non-JVM backends and richer data structures share one canonical pure-Babble implementation verified against the exact same static contract.
4. **First-class effects, ownership, and algebraic properties:** Unlike effect-blind standard libraries, every `std/...` API directly leverages Babble's three static hierarchies ([BIP044](../05-reference/bip044_babble-hierarchies.md)): pure-by-default functions, `BIP017` `fn calling f` effect forwarding, `unique`/`frozen`/`borrowed` ownership (including compile-time arena escape prevention), `BIP007` algebraic traits (`associative`, `monotone`, `injective`, `idempotent`), and `BIP047` scalar bounds.
5. **Perceus + cycle-GC native readiness:** While JVM and WasmGC delegate reclamation to their host VMs, the standard library and runtime SPI are designed from day one to support a future **Perceus** (`unique` deterministic free + FBIP reuse, RC for acyclic `shared`/`frozen`, cycle-GC fallback) native or linear-memory backend without changing user-facing APIs.

### 1.3 Goals and Non-Goals

**Goals:**
- Define the exact 11-module dependency DAG (`std/atoms`, `std/math`, `std/text`, `std/collections`, `std/func`, `std/ffi`, `std/sys`, `std/time`, `std/io`, `std/net`, `std/parallel`) and target portability guarantees.
- Specify static compile-time target-overlay resolution (`std/foo.<target>.ba` → `std/foo.<family>.ba` → `std/foo.ba`), `babble.path` (`-I`) override semantics, `StdContractTestCase` parity checking, and `babblec` AOT tree-shaking.
- Specify the hybrid capability-interface + ambient-default I/O model, tiered error handling, synchronous-looking non-colored I/O, and `std/func` integration with `BIP042` E-graph fusion.
- Provide a concrete 7-phase rollout (`BIP051-I0`–`I6`, starting with prerequisite native bitwise operators) grounded in the existing codebase.

**Non-Goals:**
- **No package manager, remote registry, or semantic versioning resolver:** `babble.path` resolves local roots and embedded resources only (matching `BIP005` §2).
- **No `async`/`await` syntax or colored async I/O runtime:** Concurrency remains structured parallelism (`BIP043`) + synchronous-looking capability I/O backed by virtual threads / fibers / JSPI (`BIP051-D9`).
- **No batteries-included application protocols or formats:** JSON, CSV, regex engines, TLS implementations, SQL drivers, calendars/timezones, and HTTP server frameworks stay out of `std` (or belong in external packages once a package ecosystem exists).
- **No mandatory user-threaded `Allocator` parameter on everyday collections:** Allocation is compiler-managed (Perceus/GC), with `Allocator`/`Arena` exposed as an opt-in SPI in `std/atoms`/`std/sys`/`std/ffi` (`BIP051-D2`).

---

## 2. State of the Art (SOTA) Survey

Modern languages solve standard-library layering, portability, memory management, FFI, and I/O in starkly different ways. Surveying **C++**, **Rust**, **Java**, **Kotlin**, **Zig**, **Python**, and **Go** highlights which patterns fit Babble's multi-target, effect-tracked design and which pitfalls to avoid.

### 2.1 Comparative Matrix

|            Language            |                                                                                   Layering & Portability Split                                                                                   |                                                            Memory / Allocator Model                                                            |                                               FFI & OS Abstraction                                               |                                                                           Collections & Functional APIs                                                                           |                                                            I/O & Concurrency Model                                                            |                                                         Error Model                                                          |
|--------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------|
| **Rust** `[RustStd]`           | Strict 3-crate ladder: **`core`** (no alloc, no OS) → **`alloc`** (heap collections) → **`std`** (OS: `fs`, `net`, `sys`, `thread`). Target `cfg` gating (`wasm32-unknown-unknown` vs `wasip2`). | Ownership + RAII; `#[global_allocator]` + unstable `Allocator` trait.                                                                          | `core::ffi` (C ABI types/CStr) + `extern "C"`; internal `std::sys::pal` abstracts OS/WASI/UEFI.                  | Owned `Vec`/`HashMap` in `alloc`; lazy zero-cost `Iterator` (`map`, `filter`, `fold`) in `core` fused by LLVM.                                                                    | Blocking `std::io`/`std::net` + separate colored `async`/`Future` ecosystem (`tokio`).                                                        | `Result<T, E>` + `Option<T>` + `?` operator; panics for bugs.                                                                |
| **Zig** `[ZigStd]`             | Monolithic `std` with **lazy comptime compilation** (only referenced decls compile per target). Explicit `std.os` / `std.posix` / `std.Io`.                                                      | **Explicit `std.mem.Allocator` injection** everywhere — zero hidden global allocator.                                                          | First-class C ABI (`@cImport`, `extern`), direct syscall tables (`std.os.linux`) / `libc` fallback.              | Managed & unmanaged generic containers over `Allocator`; imperative loops (no closures).                                                                                          | Capability-injected **`std.Io`** (2025–2026): implementation chooses blocking, fibers, or `io_uring` without coloring callers.                | Error unions `E!T` + `try`/`catch` + optional `?T`.                                                                          |
| **Kotlin** `[KMP]`             | **Multiplatform (`kotlin-stdlib`)**: `commonMain` defines portable contracts; **`expect`/`actual`** binds JVM, JS, WasmGC, and Native overlays.                                                  | Host GC on JVM/JS/WasmGC; tracing GC on Native. Zero-wrapper `java.util.*` on JVM.                                                             | Target-specific (`java.*` on JVM, `external` on JS/Wasm, `cinterop` on Native) — no single universal FFI.        | Read-only vs mutable interfaces; eager `Iterable` extensions + lazy `Sequence`; `kotlinx.io`/`ktor` live outside `stdlib`.                                                        | Blocking JVM I/O + `suspend` coroutines (`kotlinx.coroutines`) for structured async.                                                          | Unchecked exceptions + `T?` nullables (`toIntOrNull()`).                                                                     |
| **Java** `[JEP454]` `[JEP444]` | **JPMS module graph** rooted at `java.base` (`java.lang`, `java.util`, `java.io`, `java.net`) with optional higher modules (`java.net.http`).                                                    | Managed GC heap + **FFM `Arena` / `MemorySegment`** (JDK 22+) for safe deterministic off-heap memory.                                          | **FFM (`java.lang.foreign`)** pure-Java C-ABI linker replacing JNI; OS PAL private in `jdk.internal.*`.          | `java.util` interfaces (`List`, `Set`, `Map`, `Deque`); `java.util.stream` + `Gatherer`s for lazy/parallel pipelines.                                                             | Synchronous blocking I/O scaled transparently via **Project Loom virtual threads** (JDK 21+, zero coloring).                                  | Checked + unchecked exceptions; `Optional<T>`.                                                                               |
| **Go** `[GoStd]`               | Flat cohesive packages (`errors`, `io`, `io/fs`, `os`, `syscall`, `net`, `slices`, `maps`, `iter`); **tiny orthogonal interfaces** (`io.Reader`, `io.Writer`, `fs.FS`).                          | Managed GC; `sync.Pool` and pre-sized slices for allocation control.                                                                           | `syscall` / `x/sys` for OS; `cgo` for C; `//go:build` target overlays for OS/WASI/JS.                            | Built-in `slice`/`map`/`chan`; generic `slices`/`maps` + `iter.Seq` push-iterators.                                                                                               | Synchronous blocking I/O multiplexed onto **goroutines** (zero function coloring).                                                            | Multiple return `(T, error)` values; `panic` for bugs.                                                                       |
| **C++**                        | **Freestanding vs. Hosted** split (C++23/26): `<type_traits>`, `<span>`, `<algorithm>`, `<ranges>` in freestanding; `<filesystem>` in hosted (no `<net>`).                                       | Manual / RAII + template `Allocator` & `std::pmr::memory_resource`.                                                                            | Direct C ABI (`extern "C"`); OS syscalls outside the standard (POSIX/Win32).                                     | Iterator-pair `<algorithm>` + lazy composable `<ranges>` views (`views::filter \| views::transform`).                                                                             | Blocking `<iostream>` + proposed `std::execution` senders/receivers.                                                                          | Exceptions, `std::expected<T, E>`, `std::optional<T>`, error codes (fragmented).                                             |
| **Python**                     | Flat "batteries-included" stdlib (`builtins`, `sys`, `os`, `io`, `collections`, `itertools`, `functools`, `socket`, `asyncio`), now pruning legacy modules.                                      | Refcounting + cycle GC; buffer protocol (`memoryview`) for zero-copy C interop.                                                                | `ctypes` / `cffi` / C-API; `os` wraps POSIX/Win32 with runtime `NotImplementedError` on gaps.                    | Built-in `list`/`dict`/`set`; `collections.abc` protocols; lazy `itertools` + `functools`.                                                                                        | Blocking stdlib + colored `async`/`await` (`asyncio`).                                                                                        | Exceptions everywhere; `None` for lookup absence (`dict.get`).                                                               |
| **Babble (`BIP051`)**          | **4-layer strictly acyclic DAG** (`std/atoms` → pure Layer 1 → `std/ffi`/`std/sys`/`std/time` → `std/io`/`std/net`/`std/parallel`) with static target overlays & `babble.path` overrides.        | **Compiler-managed Perceus + cycle-GC** (`unique` FBIP/free, acyclic RC, cycle GC on Native; host GC on JVM/WasmGC) + `Allocator`/`Arena` SPI. | Portable traits in `std/sys` + target submodules (`std/ffi/c`, `jvm`, `js`, `wasi`) sharing `ByteSlice`/`Arena`. | Hybrid `std/atoms` core interfaces (zero-wrapper `java.util.*` on JVM) + pure-Babble Wasm/Native impls & extras in `std/collections`; unified `Seq` + `func.*` fused by `BIP042`. | **Synchronous-looking capability APIs** (Go/Loom/Zig `std.Io` style; zero `async` coloring; virtual threads / fibers / JSPI + target gating). | **Tiered:** `T?` for absence, structured `BIP028` exceptions for operational failures (`!nothrow`), runtime errors for bugs. |

### 2.2 Five Key Architectural Lessons for Babble

1. **Multi-target portability demands a strict capability ladder (Rust `core`/`alloc`/`std` & C++ freestanding/hosted):**
   If pure algorithms, strings, collections, and math depend upward on OS modules, sandboxed targets like `wasm-bare` and browsers break immediately. Enforcing a strictly acyclic 4-layer DAG guarantees that Layers 0–1 work everywhere with zero host imports.
2. **Static target overlays beat runtime `NotImplementedError` and duplicate backend codegen (Kotlin `expect`/`actual` & Go build tags):**
   Kotlin Multiplatform proves that a language targeting both JVM and WasmGC can preserve zero-wrapper `java.util.*`/`Math` performance on JVM while sharing a single pure-language implementation on Wasm and Native — *provided* every overlay is statically checked against one canonical contract.
3. **Small capability interfaces + ambient defaults give the best of Go, Zig `std.Io`, and Python:**
   Go's `io.Reader`/`io.Writer`/`fs.FS` and Zig's `std.Io` show how small interfaces decouple algorithms from concrete host transports and make testing/sandboxing effortless, while Babble's `BIP021` default parameters (`fs: io.Fs = io.fs`, mirroring `out = STDOUT`) eliminate the plumbing tax for everyday scripts.
4. **Avoid `async`/`await` function coloring when virtual threads, fibers, and JSPI exist:**
   Babble's effect system (`pure`, `io`, `volatile`, `mut`, `nothrow`, `threadsafe`) already carries rich static semantics. Following Go, Java Loom (`[JEP444]`), Zig `std.Io`, and Wasm JSPI (`[JSPI]`) keeps `std/io` and `std/net` synchronous-looking and composable with `std/func` without duplicating every interface into sync and async twins.
5. **No single FFI fits JVM, JS/Wasm, WASI, and C/Native simultaneously:**
   Sharing target-neutral memory/buffer/endian/arena primitives in `std/ffi` while separating ABI-specific bindings into `std/ffi/c`, `std/ffi/jvm`, `std/ffi/js`, and `std/ffi/wasi` avoids leaky abstractions while preserving Babble's compile-time target safety.

---

## 3. Layered Architecture & Dependency Graph (`BIP051-D1`, amended by `BIP083-D1`)

Babble's standard library consists of **14 top-level modules** (11 original `BIP051` modules plus 3 Layer-1 pure portable modules `std/binary`, `std/hash`, and `std/cli` added by [BIP083](bip083_stdlib-ergonomics-and-dogfood-lifting.md), along with 4 target-specific `std/ffi/*` submodules) organized into **4 strictly acyclic layers**. Every dependency arrow flows strictly downward (`Layer k → Layer j` with `j <= k`, and strictly acyclic within each layer):

```mermaid
flowchart TD
    subgraph L0["Layer 0: Compiler & Intrinsic Core (Auto-Imported Prelude, Zero Host Deps)"]
        atoms["std/atoms"]
    end

    subgraph L1["Layer 1: Pure Portable Standard Modules (100% Portable, wasm-bare Safe)"]
        math["std/math"]
        text["std/text"]
        binary["std/binary (BIP083)"]
        hash["std/hash (BIP083)"]
        cli["std/cli (BIP083)"]
        collections["std/collections"]
        func["std/func"]
    end

    subgraph L2["Layer 2: Host Bridge & System Capabilities (Target-Resolved Overlays)"]
        ffi["std/ffi (core + c / jvm / js / wasi)"]
        sys["std/sys"]
        time["std/time"]
    end

    subgraph L3["Layer 3: High-Level Host Services & Parallelism (Capabilities + Ambient Defaults)"]
        io["std/io"]
        net["std/net"]
        parallel["std/parallel (BIP043)"]
    end

    math --> atoms
    text --> atoms
    binary --> atoms
    binary --> text
    hash --> atoms
    cli --> atoms
    cli --> text
    collections --> atoms
    func --> atoms
    func --> collections

    ffi --> atoms
    ffi --> text

    sys --> atoms
    sys --> collections
    sys --> text
    sys --> ffi

    time --> atoms
    time --> sys

    io --> atoms
    io --> binary
    io --> collections
    io --> text
    io --> sys

    net --> atoms
    net --> collections
    net --> text
    net --> time
    net --> io
    net --> sys

    parallel --> atoms
    parallel --> collections
    parallel --> func
    parallel --> sys
```

### 3.1 Layering Invariants (`BIP051-D1`)

|    Layer    |                        Modules                        |               Direct Dependencies Allowed               |                                                                Portability Guarantee                                                                 |
|-------------|-------------------------------------------------------|---------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Layer 0** | `std/atoms`                                           | None (compiler/runtime intrinsics only)                 | Universal — runs on every target including `wasm-bare`                                                                                               |
| **Layer 1** | `std/math`, `std/text`, `std/collections`, `std/func` | `Layer 0` + lower `Layer 1` (`func → collections` only) | Universal — 100% pure/portable, zero OS/host I/O, runs on `wasm-bare`                                                                                |
| **Layer 2** | `std/ffi`, `std/sys`, `std/time`                      | `Layers 0–1` + `sys → ffi`, `time → sys`                | Pure value types & interfaces run everywhere; ambient host capabilities & `std/ffi/*` submodules are compile-time target-gated                       |
| **Layer 3** | `std/io`, `std/net`, `std/parallel`                   | `Layers 0–2` + `net → io`                               | Pure interfaces & in-memory impls run everywhere; host `Fs`/sockets/threads are compile-time target-gated (or sequential for `std/parallel` on Wasm) |

### 3.2 Breaking the `collections ↔ sys` Cycle

A naive design that places a concrete memory allocator in `std/sys` and builds `std/collections` on top of `std/sys` immediately creates a circular dependency: `std/sys` wants `list` and `map` (for `args`, `env`, directory entries, process handles), while `std/collections` wants `std/sys` (for allocation) — and `wasm-bare` needs collections with no OS at all.

`BIP051` eliminates this cycle cleanly through two complementary decisions:
1. **Compiler-managed allocation (`BIP051-D2`):** Ordinary `array of T`, `class`, `record`, and `std/collections` allocations go through the compiler's runtime model (host GC on JVM/WasmGC; Perceus + cycle-GC on future native/linear-memory targets), not an explicit `std/sys` import.
2. **Minimal `MemoryBuffer` / `Allocator` SPI interfaces in `std/atoms`:** The abstract `MemoryBuffer` view and 3-method `Allocator` capability interface live in Layer 0 (`std/atoms`), while concrete off-heap/arena allocators (`SystemAllocator`, `Arena`, `BumpAllocator`) live in Layer 2 (`std/sys` / `std/ffi`). Any module in Layer 1 (`std/collections`, `std/text`) or user code can accept an optional `Allocator` or `MemoryBuffer` without ever importing `std/sys`, and without forcing off-heap allocators to return managed `array of byte` heap objects.

### 3.3 Target Portability Matrix

|      Module       |                            `jvm`                            |                `wasm-bare`                |        `wasm-js` (Browser)         |                     `wasm-js` (Node.js)                      | `wasm-wasi` *(future)* |     `native` *(future, `BIP050`)*     | `native-nogc` *(future, `BIP050-P5` `ESP32`)* |
|-------------------|-------------------------------------------------------------|-------------------------------------------|------------------------------------|--------------------------------------------------------------|------------------------|---------------------------------------|-----------------------------------------------|
| `std/atoms`       | Full (`java.util` zero-wrapper)                             | Full (pure-Babble collections)            | Full                               | Full                                                         | Full                   | Full (`-gc boehm`/`perceus`)          | `unique`/stack subset (`MemoryBuffer`)        |
| `std/math`        | Full (`Math` overlay)                                       | Full (Wasm ops + pure Babble)             | Full                               | Full                                                         | Full                   | Full (`libm`/intrinsics)              | Full (`libm`/intrinsics)                      |
| `std/text`        | Full                                                        | Full                                      | Full                               | Full                                                         | Full                   | Full (Compact String fast path)       | Zero-heap `*Into` + ASCII predicates          |
| `std/collections` | Full                                                        | Full (acyclic pure Babble)                | Full                               | Full                                                         | Full                   | Full (acyclic pure Babble)            | Level A `unique` acyclic containers           |
| `std/func`        | Full (`BIP042` fused)                                       | Full (`BIP042` fused)                     | Full                               | Full                                                         | Full                   | Full (`BIP042` fused)                 | Fused zero-alloc `-O2` pipelines              |
| `std/time`        | Full                                                        | Pure (`Duration`/`Instant`/`Clock` trait) | Full (JS clock)                    | Full                                                         | Full                   | Full (via `libbabble_rt` PAL)         | Pure + board `babble.path` `Clock`            |
| `std/ffi`         | Core + `ffi/jvm` + `ffi/c` (typed stub; FFM in `BIP018-P2`) | Core (`ByteSlice`/endian)                 | Core + `ffi/js`                    | Core + `ffi/js`                                              | Core + `ffi/wasi`      | Core + `ffi/c` (static + `dlopen`)    | Core + static `axiom native.c.*` only         |
| `std/sys`         | Full                                                        | Traits + pure `Rng`/`Lcg32` only          | Traits + `Rng`/`Arena`             | Full (Node host)                                             | Full (WASI)            | Full (`libbabble_rt` PAL + Perceus)   | Traits + `Rng` + board override               |
| `std/io`          | Full (`java.nio`)                                           | Pure (`Reader`/`Writer`/`Bytes*`/`Path`)  | Pure + console / virtual `Fs`      | Full (Node `fs`)                                             | Full (WASI `fs`)       | Full (`libbabble_rt` POSIX/Win32 PAL) | Pure `Reader`/`Writer` + board override       |
| `std/net`         | Full (Sockets + HTTP)                                       | Pure (`IpAddr`/`SocketAddr`/`Url`)        | Pure + `HttpClient` (JSPI `fetch`) | Pure + `HttpClient` (JSPI / Node sync worker; sockets gated) | WASI sockets/HTTP      | Full (`libbabble_rt` PAL)             | Pure types + board override                   |
| `std/parallel`    | Multi-threaded (`BIP043`)                                   | Sequential (`BIP043`)                     | Sequential (until Wasm threads)    | Sequential                                                   | Sequential             | Multi-threaded (`pthreads` pool)      | Sequential / board-defined                    |

---

## 4. Memory Model & Perceus Readiness (`BIP051-D2`)

Babble's static ownership and immutability system ([BIP007](../06-archived/bip007_effects.md), [BIP016](../06-archived/bip016_consolidating-effect-annotations.md), [BIP034](bip034_immutable-def-and-mutable-var.md), [BIP044](../05-reference/bip044_babble-hierarchies.md)) already classifies values into three distinct lifetime tiers that map directly onto **Perceus** `[RLM21]` paired with an **ORC trial-deletion cycle-collecting GC** fallback (matching [BIP050](../01-drafts/bip050_compiling-to-native.md) `BIP050-P4`'s `-gc perceus` and `BIP050-P5`'s `-gc none` profiles):

|               Ownership / Modality Tier                |                                 Static Guarantee in Babble                                 |                             JVM / WasmGC Backends                             |                                                               Future Native / Linear-Memory Backend                                                                |
|--------------------------------------------------------|--------------------------------------------------------------------------------------------|-------------------------------------------------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Tier 1: `unique` (linearly owned)**                  | Exactly one live reference; `move(...)` transfers ownership; `borrowed` never escapes      | Host GC + `FbipReusePass` (`O10`) in-place `record` & collection reuse on JVM | **Zero reference-counting traffic:** deterministic compiler-inserted `drop`/`free` at last use + in-place FBIP reuse token recycling                               |
| **Tier 2: Acyclic `shared` / `frozen`**                | `record`s, `string`s, `range`s, `frozen T`, and provably acyclic graphs (`ModalKindTable`) | Host GC (strictly immutable WasmGC fields, `ACC_FINAL` on JVM)                | **Simple Reference Counting (RC):** non-atomic RC for thread-local values, atomic RC only for `Sync` values crossing `parallel` boundaries; zero GC tracing pauses |
| **Tier 3: Potentially cyclic `shared` mutable graphs** | Mutable `class` instances with reference fields that may form cycles                       | Host GC                                                                       | **RC + Cycle-Collecting GC fallback** (Nim ORC / Bacon-Rajan style trial deletion only on cyclic-capable heap objects)                                             |

### Implications for the Standard Library (`BIP051-D2`)

1. **No user-level allocator plumbing tax:** User code writes `list(1, 2, 3)` and `Deque()` without threading an allocator through every call. The compiler lowers allocation and reclamation to the target backend's memory model automatically.
2. **Perceus-friendly API signatures everywhere:**
   - Factory functions return **`unique`** fresh containers (`Deque(): unique Deque of T`, `StringBuilder(): unique StringBuilder`, `readAllBytes(...): unique array of byte`).
   - Read-only parameters default to **`borrowed`** (zero RC increments/decrements on borrow!).
   - Transforming APIs that consume ownership accept **`unique`** inputs (enabling in-place FBIP reuse on both JVM `O10` and Native Perceus!).
   - Immutable value types (`Path`, `Duration`, `Instant`, `IpAddr`, `Url`, `IoError`) are **`record`s** (acyclic, `frozen`-compatible, `Send & Sync`, eligible for `ScalarReplacePass` `O9` SROA and zero-cycle RC).
3. **Clear separation between compiler runtime allocation and user-facing `MemoryBuffer` / `Allocator` SPI:**
   - **Compiler/runtime object allocation** (`babble_alloc` / `babble_free` in `BIP050` §8.1's `libbabble_rt.a`) manages Babble heap objects (`class`, `record`, `array of T`, `string`) transparently beneath Perceus/Boehm/host GC.
   - **User-facing `Allocator` & `Arena` SPI (`std/atoms`, `std/sys`, `std/ffi`)** allocates opaque, bounds-checked **`unique MemoryBuffer`** views (backed zero-copy by `java.lang.foreign.MemorySegment` on JVM 22+, raw `{ ptr, len }` on future Native, and `byte[]` on `wasm-bare`/JVM 21) — never forcing off-heap allocations through managed `array of byte` object headers! This serves C FFI (`std/ffi/c`), zero-copy I/O byte buffers (`std/io`), strided `BIP033` tensor storage (`std/tensor`), and future `BIP050-P5` `-gc none` arenas, with `borrowed` statically rejecting use-after-close at compile time (`BIP018` §3.1).

---

## 5. Module Resolution, Static Target Overlays & `babble.path` (`BIP051-D3`, `BIP051-D4`, `BIP051-D5`)

### 5.1 Unifying Module Import Classification (`BIP051-D3`)

Under `BIP005-D2`, `import(name)` handles both Babble modules and JVM Java packages:
- Today, 11 sites across the codebase check `name.endsWith(".ba")` (`BlockScopes`, `EffectModifiers`, `ExpressionTyper`, `ScopeAnalysis`, `TypeAnnotations`, `TypeChecks`, `RuntimeShaker`, `ImportFunction`, `ModuleImportFunction`, `WasmPortabilityChecker`, and `BabbleScriptEngine`).
- Under **`BIP051-D3`**, all 11 sites delegate to a single runtime helper `org.babblelang.runtime.Module.isBabbleModulePath(String name)`:

```java
public static boolean isBabbleModulePath(String name) {
    return name.endsWith(EXTENSION) || isStdPath(name);
}

public static boolean isStdPath(String name) {
    return name.startsWith("std/") && name.length() > 4 && !name.endsWith(EXTENSION);
}
```

Rules:
- `import("std/math")`, `import("std/io")`, and `import("std/ffi/c")` are **static Babble module imports** — unambiguous with Java packages (Java package names never contain `/`) and matching `BIP005-D5` and `BIP043`.
- Relative file imports continue to end in `.ba` (`import("../core/vec3.ba")`).
- Writing `import("std/math.ba")` is normalized or rejected with a clear hint (`Use import("std/math") without the .ba suffix for standard library modules`) so one canonical module key (`std/math`) exists per stdlib module.
- Dynamic `import(expr)` where `expr` evaluates to `"std/math"` at runtime works on JVM when the module is present in the `ModuleSource` (or statically bundled in `babblec`), and remains a compile-time error on Wasm targets (`BIP025` §5.1).

### 5.2 Static Compile-Time Target-Overlay Resolution (`BIP051-D4`)

Every `CompilationTarget` (`org.babblelang.analysis.CompilationTarget`) defines a deterministic **overlay specificity chain** from most specific to portable fallback:

|          `CompilationTarget`          |     Overlay Suffixes Probed (in order)     |                 Example for `import("std/math")`                 |
|---------------------------------------|--------------------------------------------|------------------------------------------------------------------|
| `JVM`                                 | `[".jvm.ba", ".ba"]`                       | `std/math.jvm.ba` → `std/math.ba`                                |
| `WASM_JS`                             | `[".wasm-js.ba", ".wasm.ba", ".ba"]`       | `std/math.wasm-js.ba` → `std/math.wasm.ba` → `std/math.ba`       |
| `WASM_BARE`                           | `[".wasm-bare.ba", ".wasm.ba", ".ba"]`     | `std/math.wasm-bare.ba` → `std/math.wasm.ba` → `std/math.ba`     |
| `WASM_WASI` *(reserved)*              | `[".wasm-wasi.ba", ".wasm.ba", ".ba"]`     | `std/math.wasm-wasi.ba` → `std/math.wasm.ba` → `std/math.ba`     |
| `NATIVE` *(future, `BIP050-P1`)*      | `[".native.ba", ".ba"]`                    | `std/math.native.ba` → `std/math.ba`                             |
| `NATIVE_NOGC` *(future, `BIP050-P5`)* | `[".native-nogc.ba", ".native.ba", ".ba"]` | `std/math.native-nogc.ba` → `std/math.native.ba` → `std/math.ba` |

**Keeping Native overlays OS-neutral via Cosmopolitan Libc & `babble_rt.hpp` (`BIP050`):**
Because `BIP050` compiles `-target native` into single-file 6-OS dual-architecture (`x86_64` + `aarch64`) fat APE executables via `cosmoc++` / Cosmopolitan Libc (`cosmopolitan.a`), duplicating `std/io`, `std/net`, `std/sys`, and `std/time` into separate `.native-linux.ba` / `.native-macos.ba` / `.native-windows.ba` Babble overlays would fragment the stdlib. Instead, **`std/*.native.ba` stays one OS-neutral Babble overlay per module** calling portable POSIX / `babble_rt.hpp` helpers (`axiom native.c.*`), while **`NATIVE_NOGC`** (`-gc none` / `ESP32`) uses `.native-nogc.ba` overlays to statically gate out GC-dependent or hosted-OS capabilities (and board-specific `ESP32` firmware can override `std/sys`/`std/io` via `babble.path` `-I`).

**Critical invariant — canonical `ModuleId` identity:**
Regardless of whether `import("std/collections")` resolves to `std/collections.jvm.ba`, `std/collections.wasm.ba`, or `std/collections.ba`, its logical `ModuleId` display name and nominal type-ID prefix remain **`std/collections`** (e.g., `std/collections#Deque`, `std/io#IoError`). Target-specific internal helper files (e.g., `std/internal/jvm_io.ba`) may be imported privately by an overlay without polluting the public module namespace.

**Target-gated modules and exports:**
- A target-only module such as `std/ffi/jvm` ships **only** `std/ffi/jvm.jvm.ba` (no `.ba` fallback). Resolving it on `WASM_JS` or `WASM_BARE` finds no matching file and fails statically at compile time:

```text
Error: Module std/ffi/jvm is not available on target wasm-js (line 1, column 11)
```

- A partially supported module such as `std/io` ships `std/io.ba` (all pure interfaces `Reader`/`Writer`/`Fs`/`Path` + `BytesReader`/`BytesWriter`/`BufferedReader`), `std/io.jvm.ba` (adding ambient `fs`, `stdin`, `stdout`, `stderr`), and `std/io.wasm-bare.ba` (omitting ambient host `fs`, so referencing `io.fs` on `wasm-bare` fails statically with a clear target-portability diagnostic while `io.Reader` and `io.Path` work everywhere).

### 5.3 `babble.path` Search Roots & Stdlib Override Precedence (`BIP051-D5`)

Users and embedders can configure search roots via:
1. CLI flag: `-I <dir>` (repeatable) or `-path <dir1:dir2>` (using `File.pathSeparator`),
2. System property: `-Dbabble.path=<dir1:dir2>`, or
3. `BabbleScriptEngine` attribute: `BabbleScriptEngine.MODULE_PATH` (`List<ModuleSource>`).

Resolution order for `StdModuleSource` (wrapping the engine's primary `ModuleSource`):

```mermaid
flowchart TD
    REQ["Static or runtime import(name)"]
    CHK{"Module.isStdPath(name)?"}
    USER["Primary ModuleSource\n(relative to importer, .ba files)"]
    PATH["For each root in babble.path (-I)\nprobe target overlay chain:\nstd/foo.TARGET.ba -> std/foo.FAMILY.ba -> std/foo.ba"]
    EMBED["Embedded ClassPathModuleSource\n(org/babblelang/std/)\nprobe same target overlay chain"]
    ERR["Compile-time Error:\nModule std/foo is not available\non target T"]
    FOUND["Resolved ModuleId\nkey: std:PATH@TARGET\ndisplayName: std/PATH"]

    REQ --> CHK
    CHK -->|"No (.ba)"| USER
    CHK -->|"Yes (std/...)"| PATH
    PATH -->|"Found (user override)"| FOUND
    PATH -->|"Not found"| EMBED
    EMBED -->|"Found (built-in std)"| FOUND
    EMBED -->|"Not found"| ERR
```

- **Why `babble.path` precedes embedded `std/` (`BIP051-D5`):** Embedded, bare-metal, sandboxed, or custom-host applications (such as future `BIP050-P5` `ESP32` `-gc none` firmware, game engines, or sandboxed hosts supplying a custom `std/sys` allocator or virtual `std/io` filesystem) can override individual `std/...` modules cleanly without forking the Babble compiler.
- **User `.ba` library lookup (`BIP051-D14`, settling `BIP051-Q4`):** For non-relative `.ba` imports (paths not starting with `./`, `../`, or `/`), the resolver probes relative to the importing module first and then falls back to `babble.path` (`-I`) roots left-to-right — completing `BIP005-D5` cleanly alongside `std/...` overrides.
- **Safety rail:** A CLI/engine flag `--no-std-override` (`-Dbabble.std.allowOverride=false`) locks `std/...` to embedded resources for untrusted multi-tenant hosts.
- **Caching & staleness (`BIP005` §9):** `BabbleScriptEngine`'s module cache includes `CompilationTarget` and the resolved `ModuleId.version()` (content hash for `babble.path` files, build-constant resource hash for embedded `std/`), so switching targets or editing a `babble.path` override invalidates stale cached analyses immediately.

### 5.4 Static Contract Verification (`StdContractTestCase`)

Because target overlays (`*.jvm.ba`, `*.wasm.ba`, `*.native.ba`) must never drift in signature, nullability, or effects:
- Every portable `std/<mod>` defines a canonical contract (`std/<mod>.ba` itself when pure-Babble is complete, or `std/<mod>.contract.ba` in `src/test/resources/` / `org/babblelang/std/` for capability modules).
- `StdContractTestCase` runs in `mvn test` and compiles every overlay under its corresponding `CompilationTarget`, extracting each overlay's `TypedModuleSummary` (`BIP005` M3, `BIP027`) and asserting:
1. **Export parity:** Every contract export exists in every supported target overlay (and any target-omitted ambient capability is explicitly listed in the target's capability manifest).
2. **Type & nullability parity:** Exported types, parameter types, default arguments, generic bounds, and `T` vs `T?` nullability match identically.
3. **Effect, algebraic & bound parity:** Every overlay satisfies at least the contract's `BIP016` effects (`pure`, `nothrow`, `threadsafe`, `calling`), `BIP007` algebraic properties (`associative`, `monotone`, `injective`, `idempotent`), and `BIP047` return bounds (`nonneg`, `positive`, `nonzero`).
4. **Formatter & SLL parity:** Every `.ba` file under `src/main/resources/org/babblelang/std/` is checked by `FormatterTestCase` and `ParserGrammarTestCase` (pure `SLL`).

### 5.5 `babblec` AOT Bundling & Tree-Shaking

When `babblec` compiles a program for `-target jvm` ([BIP006](bip006_module-sources-and-aot.md)), `-target wasm-js` / `-target wasm-bare` ([BIP025](bip025_compile-to-wasm.md)), or `-target native` ([BIP050](../01-drafts/bip050_compiling-to-native.md)):
- Statically imported `std/...` modules (including any `babble.path` overrides) are compiled alongside user modules through `compileProgram(...)`.
- Cross-module small-export inlining (`BIP014-D2`) and `-O2` `PipelineRewritePass` (`BIP042`) inline and fuse `std/math`, `std/func`, and `std/collections` helpers across module boundaries with zero abstraction penalty.
- `RuntimeShaker` (JVM), `WasmProgramLinker` dead-code elimination (Wasm), and LLVM linker GC (Native) strip every unreferenced `std/...` module, class, and function from the output artifact, keeping standalone jars, `.wasm` binaries, and native executables compact and reproducible.

### 5.6 Debug Info, Stack Traces & Obfuscation Contract (`BIP062` Alignment)

Integrating `std/...` cleanly with [BIP062](bip062_diagnostics-stack-traces-and-debug-info.md) (which supersedes archived [BIP049](../06-archived/bip049_debug-info-stack-traces-and-diagnostics.md)) establishes three explicit invariants:
1. **Cross-module `InlineSite` & stack-trace parity (`BIP062-D7`):** Because `std/math`, `std/func`, and `std/collections` rely heavily on cross-module inlining, `BabbleFrame.moduleName` and `InlineSite.calleeModule` record the **canonical logical module path** (`std/math`, `std/func`) so runtime stack traces stay identical across `interpret`, JVM, Wasm, and Native — while `-dbg` SMAP / `.wasm.map` debug mappings record the exact resolved overlay resource (`std/math.jvm.ba` vs `std/math.wasm.ba`) so source debuggers step accurately into the compiled overlay.
2. **Future `-obfuscate` Build ID completeness (deferred from archived `BIP049` §7):** When deterministic production obfuscation lands in a future BIP, its cryptographic Build ID (`[build:xxxxxxxx]`) MUST hash the resolved bytes of every compiled `std/...` module (including whichever target overlay and `babble.path` override was selected), so `babble -deobfuscate` reproduces identical symbol/line maps even when custom `babble.path` overrides are active.
3. **Future `-obfuscate` default behavior (deferred from archived `BIP049` §7):** Under a future `babblec -obfuscate`, `std/...` modules are obfuscated alongside user modules (and recovered transparently by `babble -deobfuscate` from the matching commit + `babble.path`), while any externalized `record` names (such as logged `IoError` types) follow standard `-keep` rules.

---

## 6. Cross-Cutting Conventions: Prelude, Capabilities, Errors & Concurrency

### 6.1 Implicit Prelude (`std/atoms`, `BIP051-D6`)

`std/atoms` is automatically in scope at the root of every Babble file and REPL session (replacing the ad-hoc split between `Implicits.create()` and `src/main/java/org/babblelang/axioms/builtins.ba`).
- **Auto-imported:** primitive scalar types & conversions (`byte`..`string`), `null`, `any`, `nothing`, `array`, `range`, `exception`, core collection interfaces & factories (`list`, `set`, `sortedset`, `map`, `sortedmap`, `entry`), core protocol interfaces (`Iterable`, `Iterator`, `Comparable`, `Comparator`, `Appendable`, `Closer`, `MemoryBuffer`, `Allocator`, `Send`, `Sync`), ownership/builtin operators (`move`, `freeze`, `discard`, `same`, `classof`, `assert`, `import`), and quick-start I/O (`print`, `println`, `STDOUT`, `STDERR`; legacy French aliases `affiche`/`afficherc`/`suppose`/`importe` remain in `Implicits` for backwards compatibility).
- **Explicitly imported:** all Layer 1–3 modules (`import("std/math")`, `import("std/text")`, `import("std/collections")`, `import("std/func")`, `import("std/ffi")`, `import("std/sys")`, `import("std/time")`, `import("std/io")`, `import("std/net")`, `import("std/parallel")`). Keeping `sin`, `cos`, `log`, `min`, `max`, `open`, `sleep`, etc. out of the implicit prelude prevents accidental name collisions in user code.

### 6.2 Hybrid Capability Model & Contextual `io` (`BIP051-D7`, `BIP051-D13`)

Every host-interacting subsystem (`std/sys`, `std/time`, `std/io`, `std/net`) separates **pure capability interfaces** from **ambient `io`-marked host defaults**:

```babble
def io = import("std/io")

;; Reusable, mockable, sandbox-safe library code:
;; defaults to the host filesystem on JVM/Node/Native,
;; while tests and browser/wasm-bare callers pass a virtual Fs!
export def loadTitle = fn io (path: string, fs: io.Fs = io.fs): string -> (
    def text = fs.readText(path)
    text.trim()
)

;; Convenient one-liner for scripts and CLI tools:
def title = loadTitle("README.md")
```

- **Contextual `io` keyword (`BIP051-D13`):** Because `IO` only ever appears in `effectPrefix` (immediately after `fn`/`init`/`axiom`) and never begins any other expression or type rule in `Babble.g4`, `BIP051-I1` makes `io` a pure-`SLL` contextual keyword valid as a `def`/parameter name, expression identifier, and `typeName` qualifier — letting users write `def io = import("std/io")` and `fs: io.Fs = io.fs` directly while keeping `fn io (...)` unambiguous.
- Calling `loadTitle("README.md")` on JVM/Node/Native binds `fs` to `io.fs` automatically (exact same ergonomic pattern as `out = STDOUT` in `examples/raytracer`).
- Calling `loadTitle("README.md", fs: memFs)` compiles and runs identically on **every** target — including `wasm-bare` and browsers — because `io.fs` is never referenced.
- Referencing `io.fs` directly on `wasm-bare` fails statically at compile time.

### 6.3 Tiered Error Model & Closed Error Kinds (`BIP051-D8`, `BIP051-D15`)

Babble's `std/...` avoids both Go/Rust's propagation noise (Babble has no `?` union-unwrap operator) and Python/Java's exception-driven parsing by applying a strict three-tier rule:

|                Failure Category                |                                                                        Representation                                                                        |               `nothrow`?                |                                                                   Examples                                                                    |
|------------------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------|-----------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------|
| **1. Expected absence / malformed input**      | Nullable `T?`                                                                                                                                                | **Yes** (`nothrow`)                     | `text.parseInt("42"): int?`, `map.get(k): V?`, `deque.popFirst(): T?`, `sys.env.get(k): string?`, `net.Url.parse(s): Url?`, `seq.first(): T?` |
| **2. Operational / external I/O failure**      | Structured `BIP028` Babble `record` exception (`IoError`, `NetError`, `SysError`, `FfiError`) with closed `BIP040` `private init` `*Kind` enum-pattern class | **No** (tracked statically by `BIP016`) | `fs.readText(path)`, `net.connect(addr)`, `ffi.c.Library.open(name)`, `io.copy(src, mut dst)`                                                 |
| **3. Programmer bug / precondition violation** | Core `exception` / runtime bounds / `AssertionError`                                                                                                         | **No**                                  | `arr.get(-1)`, `slice.readI32Le(oob)`, `assert(cond)`, `deque.peekFirst()!`                                                                   |

Structured operational errors are immutable `record`s whose `kind` field is a **closed enum-pattern class** (`IoErrorKind`, `NetErrorKind`, `SysErrorKind`, `FfiErrorKind` using `BIP040` `private init` + static singleton constants, `BIP051-D15`). This gives compile-time typo safety, human-readable `toString()`, and a 100% source-compatible upgrade path when native Babble `enum`s (`BIP038-D3`) land. Consistent with `BIP062-D5` (formerly `BIP049-D3`), neither `exception` nor structured `std` errors expose a user-callable `.stackTrace()` method — stack traces stay at the host/CLI/debugger boundary to preserve `BIP016` purity and cross-mode determinism:

```babble
def io = import("std/io")

def content = try (
    io.fs.readText("config.txt")
) catch e: io.IoError then (
    match e.kind
        case io.IoErrorKind.NOT_FOUND then ("default")
        else (throw e)
)
```

### 6.4 Synchronous-Looking Capability I/O (`BIP051-D9`)

All `std/io` and `std/net` operations are written as plain synchronous `fn io` calls with **zero `async`/`await` coloring**:
- **JVM (JDK 21+):** Blocking operations run transparently on Project Loom virtual threads (`[JEP444]`) and interoperate cleanly with `BIP018` `StructuredTaskScope` and `BIP043` `parallel`.
- **Future Native backend:** Backed by OS threads or green-thread/fiber schedulers underneath the `std/io` / `std/net` capability implementation (mirroring Go and Zig `std.Io`).
- **WebAssembly (`wasm-js`):** `HttpClient` uses WebAssembly **JSPI** (`[JSPI]`, suspending across JS `Promise`s without coloring Babble callers) or Web Worker sync bridges; raw TCP/UDP sockets are statically gated out on browser targets.

### 6.5 Deterministic Resource Cleanup (`io.using` & `ffi.withArena`)

Because Babble already has `BIP028` `try`/`finally` with automatic `addSuppressed` and `BIP016`/`BIP017` `borrowed` + `fn calling f`, deterministic resource management requires zero new syntax:

```babble
;; Guaranteed close() even on exception or early return;
;; `f` cannot return or store the borrowed resource outside the block.
export def using = fn of (R: Closer, T) calling f (
    unique resource: R,
    f: fn (r: R): T
): T -> (
    try (
        f(resource)
    ) finally (
        resource.close()
    )
)
```

---

## 7. Detailed Module Specifications

### 7.1 `std/atoms` (Layer 0 — Implicit Prelude)

Formalizes the compiler-known primitives that cannot be implemented purely in user Babble:
- **Primitives & built-in types:** `byte`, `short`, `int`, `long`, `float`, `double`, `bool`, `char`, `string`, `null`, `any`, `nothing`, `array of T`, `range of T`, `exception`.
- **Core collection interfaces & constructors:** `List of T`, `Set of T`, `SortedSet of T`, `Map of (K, V)`, `SortedMap of (K, V)`, `Entry of (K, V)` and factories `list(...)`, `set(...)`, `sortedset(...)`, `map(...)`, `sortedmap(...)`, `entry(k, v)`.
- **Core protocol & marker interfaces:**

```babble
export def Iterable of T = interface (
    def iterator: fn (): Iterator of T
)
export def Iterator of T = interface (
    def hasNext: fn (): bool
    def next: fn mut (): T
)
export def Comparable of T = interface (
    def compareTo: fn (other: T): int
)
export def Comparator of T = interface (
    def compare: fn (a: T, b: T): int
)
export def Appendable = interface (
    def append: fn mut (s: string): Appendable
)
export def Closer = interface (
    def close: fn io (): null
)
export def MemoryBuffer = interface (
    def size: fn nothrow (): int
    def getByte: fn (index: int): byte
    def setByte: fn mut (index: int, value: byte): null
)
export def Allocator = interface (
    def alloc: fn mut (size: int, align: int = ...): unique MemoryBuffer
    def realloc: fn mut (unique buf: MemoryBuffer, newSize: int, align: int = ...): unique MemoryBuffer
    def free: fn mut (unique buf: MemoryBuffer): null
)
;; Auto-derived erased concurrency markers (BIP043):
;; export def Send = interface ()
;; export def Sync = interface extends Send ()
```

- **Compiler intrinsics & prelude wiring (`BIP051-D22`):** `move`, `freeze`, `discard`, `same`, `classof`, `assert`, scalar conversions (`byte()`..`string()`), `print`, `println`, `STDOUT`, `STDERR` (bound alongside `STDOUT` in `Implicits` and `Launcher`), `import`. `std/atoms` is auto-imported into the implicit prelude: `Iterable`, `Iterator`, `Comparable`, `Comparator`, and `Appendable` alias the existing zero-wrapper portable JVM/Wasm protocol types (`java.lang.Iterable`, `java.util.Iterator`, `java.lang.Comparable`, `java.util.Comparator`, `java.lang.Appendable`), while `Closer`, `MemoryBuffer`, and `Allocator` are pure-Babble interfaces (also re-exported by `import("std/atoms")`).

### 7.2 `std/math` (Layer 1 — Pure Portable)

Zero-I/O, `wasm-bare`-safe numeric library carrying full `BIP019`/`BIP042`/`BIP047` effect, algebraic, and bound annotations:
- **Constants:** `PI`, `TAU`, `HALF_PI`, `E`, `SQRT2`, `INFINITY`, `NEG_INFINITY`, `NAN`.
- **Elementary functions (`pure nothrow foldable`):** `sqrt` (`monotone nonneg`), `cbrt` (`monotone injective`), `sin`, `cos`, `tan`, `asin`, `acos`, `atan`, `atan2`, `sinh`, `cosh`, `tanh`, `exp` (`monotone injective nonneg`), `log`, `log2`, `log10`, `pow`, `hypot` (`nonneg`).
- **Rounding, ordering & interpolation (`overload` sets for `int`/`long`/`float`/`double`):** `abs` (`idempotent nonneg` on float/double), `min` (`commutative associative idempotent`), `max` (`commutative associative idempotent`), `clamp`, `floor` (`monotone idempotent`), `ceil` (`monotone idempotent`), `round`, `trunc`, `signum` (`monotone idempotent`), `lerp`, `smoothstep`, `toRadians`, `toDegrees`.
- **Classification & bit intrinsics (`pure nothrow`):** `isNaN`, `isInfinite`, `isFinite`, `leadingZeros`, `trailingZeros`, `bitCount`, `rotateLeft`, `rotateRight`, `floatToBits`, `bitsToFloat`, `doubleToBits`, `bitsToDouble`.
- **Overlay & reproducibility strategy (`BIP051-D16`):** `std/math` guarantees **exact bit-for-bit `fdlibm` / `StrictMath` determinism by default** across JVM, WebAssembly, and Native (preserving exact `.batest.md` differential parity and byte-identical `examples/raytracer/assets/scene.ppm` across every OS and CPU). `std/math.jvm.ba` delegates transcendentals to `java.lang.StrictMath` and IEEE-754 exact / bit ops (`sqrt`, `abs`, `floor`, `ceil`, `min`, `max`, `leadingZeros`, …) to `java.lang.Math`/`Integer`/`Long`/`Double`; `std/math.wasm.ba` and `std/math.native.ba` lower IEEE-754 exact ops to native Wasm/LLVM instructions and transcendentals to deterministic `fdlibm` (replacing and removing `examples/raytracer/core/math.ba`). The portable `internal/fdlibm_trig.ba` and `internal/fdlibm_exp.ba` are line-by-line ports of `java.lang.FdLibm`, including the Payne-Hanek `__kernel_rem_pio2` reduction of huge arguments, and return `StrictMath`'s exact bits (`BIP032` round 23). The port tests zeros by their bits, because Babble's `==` tells `-0.0` from `0.0`. An optional fast/relaxed math escape hatch can be added later if benchmarks ever warrant it.

### 7.3 `std/text` (Layer 1 — Pure Portable)

Pure string building, Unicode encoding, and `nothrow` parsing needed by `std/ffi`, `std/io`, and `std/net`:
- **`StringBuilder`:** `unique`-friendly mutable string builder (`append`, `appendChar`, `appendLine`, `length`, `clear`, `toString`); backed by `java.lang.StringBuilder` in `std/text.jvm.ba` and pure Babble over `array of char` in `std/text.ba`.
- **UTF-8 / UTF-16 encoding (`pure`, with zero-heap caller-buffer variants for future `BIP050-P5` `-gc none` Level B / `ESP32`):**
- `encodeUtf8(s: string): unique array of byte` (direct byte copy from `BIP050-D6`'s UTF-8 primary `BabbleString`)
- `encodeUtf8Into(s: string, mut dst: array of byte, offset: int = 0): int` (`nothrow`-friendly caller-buffer encoding returning bytes written, zero heap allocation)
- `decodeUtf8(bytes: array of byte, offset: int = 0, len: int = bytes.size()): string?` (`nothrow`, returns `null` on invalid UTF-8)
- `decodeUtf8Lossy(bytes: array of byte, offset: int = 0, len: int = bytes.size()): string` (`nothrow`, replaces malformed sequences with U+FFFD)
- **Safe `nothrow` parsing (`T?`):** `parseInt(s: string, radix: int = 10): int?`, `parseLong(s: string, radix: int = 10): long?`, `parseFloat(s: string): float?`, `parseDouble(s: string): double?`, `parseBool(s: string): bool?`.
- **Formatting & character predicates:** `join(items: Iterable of string, sep: string): string`, `repeat(s: string, n: int): string`, `padLeft`, `padRight`, `formatIntInto(n: int, mut dst: array of byte, offset: int = 0, radix: int = 10): int`, `isAsciiDigit`, `isAsciiAlpha`, `isWhitespace` (zero Unicode table overhead on `ESP32`), plus hex/base64 codecs (`encodeHex`, `decodeHex`, `encodeBase64`, `decodeBase64`).

### 7.4 `std/collections` (Layer 1 — Hybrid Core Impls & Richer Structures, `BIP051-D10`)

- **Portable canonical implementations of core interfaces (mandated statically acyclic):**
  - `ArrayList of T` (dynamic array over `array of T`), `LinkedHashSet of T` & `LinkedHashMap of (K, V)` (open-addressed hash table storing insertion-order `next`/`prev` links as `int` indices in parallel arrays rather than doubly-linked object references, preserving insertion order per `BIP011-D2`), and `TreeSet of T` & `TreeMap of (K, V)` (parent-pointer-free B-Tree or explicit-stack red-black tree over `Comparable`/`Comparator`).
  - **Why acyclic layouts are mandatory (`BIP050-P4`/`BIP050-P5`):** Avoiding doubly-linked object cycles and parent pointers guarantees every `std/collections` container is **`ModalKindTable`-acyclic**, so `BIP050`'s `-gc perceus` skips the ORC trial-deletion cycle collector completely on collection nodes (zero cycle-collector overhead!) and `BIP050-P5`'s `-gc none` Level A (`unique`-only heap) accepts `unique` collections cleanly!
  - **Fail-fast `modCount` policy (`BIP051-D17`):** Pure-Babble `std/collections` tracks `var modCount: int` and enforces fail-fast concurrent-modification checks in `interpret`, `-O0`, `-O1`, and `-dbg` builds (closing `BIP025` §7.2's divergence during development and debugging), while `-O2` elides `modCount` checks for peak loop throughput (and `HirEffectAnalysis` can additionally elide checks soundly whenever a loop body does not mutate the iterated collection).
  - On **WebAssembly 3.0** and future **Native (`BIP050-P2`)**, `list()`, `set()`, `sortedset()`, `map()`, `sortedmap()` bind statically to these pure-Babble classes — retiring the 2,934 lines of hand-emitted Wasm collection bytecode in `WasmListOpsGen`, `WasmMapSetOpsGen`, and `WasmCollectionOpsGen` and eliminating any C collection rewrite in `BIP050`!
  - On **JVM (`BIP051-D18`, settling `BIP051-Q3`)**, `std/collections.jvm.ba` aliases `ArrayList`, `LinkedHashSet`, `LinkedHashMap`, `TreeSet`, and `TreeMap` directly to `java.util.*` (matching `list()`..`sortedmap()` so the JVM exposes one canonical class per type with zero-wrapper `BIP011` identity), while `BatestTestCase` automatically runs portable `src/test/batest/std/*.batest.md` specs under both default JVM overlays and `forcePortable = true` (`[portable]`; JVM-only overlay specs live under `src/test/batest/std/jvm/`), and `-crib` supports `babble.std.*.ba` probes + `forcePortable=true` for millisecond stdlib coverage hill-climbing.
  - The portable hash tables and list searches compare elements like `Object.equals` (`col_list.keyEq`, `BIP032` round 23), not with Babble's numeric `==`: `1`, `1L`, `byte(1)` and `1.0` are distinct keys and `NaN` finds itself, as in `java.util`. One divergence remains open as a tracked design trade-off. The portable classes compare by identity and print their class name, while the `java.util` aliases compare and print by contents. Closing it needs a user-definable `==` and effects that follow type arguments (`BIP032` §9).
- **Richer portable structures (shared across all backends):**
  - `Deque of T` — circular ring buffer (`pushFirst`, `pushLast`, `popFirst(): T?`, `popLast(): T?`, `peekFirst(): T?`, `peekLast(): T?`, `size`, `isEmpty`).
  - `PriorityQueue of T` — binary min-heap (`push`, `pop(): T?`, `peek(): T?`, optional `comparator:`).
  - `BitSet` — compact `array of long`-backed bit vector (`get`, `set`, `clear`, `flip`, `cardinality`, `and`, `or`, `xor`).
  - `LruCache of (K, V)` — bounded-capacity least-recently-used cache.
  - `Trie of V` / `MutableTrie of V` & `DaTrie of V` (plus `trie()` / `trieFrom(entries)` factories) — read-only and mutable string-keyed trie interfaces backed by a statically acyclic Aoe/`libdatrie`-style reduced double-array (`BASE`/`CHECK` + O(1) free list + auto-compacting flat `TAIL` pool + explicit `compact()`) over CESU-8 byte transitions for exact `string.compareTo` / `string.startsWith` parity (`firstKey`, `lastKey`, `hasPrefix`, lazy `entriesWithPrefix` / `keysWithPrefix`, `longestPrefixOf`, lazy `commonPrefixesOf`).
- **Portable collection & array algorithms:**
  - `sort(mut xs: list of T)` / `sortBy(mut xs: list of T, cmp: Comparator of T)` (stable merge/Timsort, `fn calling cmp`), `sortArray`, `binarySearch(xs, key): int`, `reverse(mut xs)`, `swap(mut xs, i, j)`, `fill(mut xs, v)`, `copyOf(xs)`.

### 7.5 `std/func` (Layer 1 — Unified Functional Pipelines & `BIP042` Fusion, `BIP051-D11`)

Provides **both** a lazy fluent `Seq of T` pipeline and top-level combinators symmetric with `std/parallel` ([BIP043](bip043_parallelism.md)):

```babble
def func = import("std/func")

;; 1. Lazy fluent Seq pipeline — zero intermediate lists, lifted to BIP042 PIPE_* at -O2:
def total = func.seq(0..100000)
    .filter(fn (x: int): bool -> (x mod 2 == 0))
    .map(fn (x: int): int -> (x * 3 + 1))
    .filter(fn (y: int): bool -> (y < 1000))
    .reduce(0, fn associative (a: int, b: int): int -> (a + b))

;; 2. Top-level helpers (symmetric with std/parallel.map / filter / reduce):
def squares = func.map(0..<10, fn (x: int): int -> (x * x))
def evens = func.filter(squares, fn (x: int): bool -> (x mod 2 == 0))
def sum = func.reduce(evens, 0, fn associative (a: int, b: int): int -> (a + b))
```

- **`Seq of T` (implements `Iterable of T`):**
  - Constructors: `func.seq(xs: Iterable of T)`, `func.seqArray(xs: array of T)`, `func.empty()`, `func.iterate(seed, step)`, `func.generate(f)`.
  - Intermediate lazy transforms (`fn calling f`): `.map(f)`, `.filter(p)`, `.flatMap(f)`, `.distinct()`, `.take(n)`, `.drop(n)`, `.takeWhile(p)`, `.dropWhile(p)`, `.zip(other)`, `.enumerate()`, `.chunked(n)`.
  - Terminal sinks (`fn calling f`): `.toList(): unique list of T`, `.toSet(): unique set of T`, `.forEach(f)`, `.reduce(init, op)`, `.fold(init, op)`, `.any(p)`, `.all(p)`, `.none(p)`, `.count()`, `.first(): T?`, `.find(p): T?`, `.minBy(key)`, `.maxBy(key)`, `.groupBy(keyFn)`.
- **Top-level helpers (`fn calling f`):** `map`, `filter`, `flatMap`, `reduce`, `fold`, `forEach`, `any`, `all`, `zip`, `distinct`, `partition`, `groupBy`, `flatten`, `compose`, `identity`.
- **`BIP042` E-Graph Fusion Contract (`HirPipelineLifter`):**
  - Top-level `func.map`/`func.filter`/`func.reduce`/`func.distinct` are small inlineable pure-Babble loops; after `InlinePass`, they already lower into the exact `def tmp = list(); for ...` shapes `HirPipelineLifter` lifts today!
  - In addition, `HirPipelineLifter` recognizes direct `func.seq(src)...` fluent chains (`BIP051-I3`), lifting `Seq` stages directly into `PIPE_SRC`/`PIPE_RANGE`/`PIPE_MAP`/`PIPE_FILTER`/`PIPE_DISTINCT`/`PIPE_TAKE_WHILE`/`PIPE_FOLD`/`PIPE_FOR_EACH` without ever allocating a single `Seq` wrapper object, `Iterator`, or intermediate `ArrayList` at `-O2` across both JVM and WebAssembly 3.0.
  - Effect forwarding (`BIP017` `fn calling f`) ensures pure callbacks keep the entire pipeline `pure` (and `nothrow`/`@TERMINATING` when provable), while `associative`/`monotone`/`injective` callbacks trigger `PipelineRules` `R4`–`R8` automatically.

### 7.6 `std/ffi` & Target Submodules (Layer 2 — Foreign Boundary, `BIP051-D12`)

- **Portable core (`std/ffi` — works on all targets including `wasm-bare`):**
  - `ByteSlice` / `MemoryBuffer` — bounds-checked mutable or `frozen` byte views over heap `array of byte` or off-heap memory, with explicit endianness accessors (`readI16Le`, `readI32Le`, `readI64Le`, `readF32Le`, `readF64Le`, and `*Be` / `write*` counterparts), `slice(offset, len)`, and `copyFrom`/`copyTo`.
  - `Arena` + `withArena(fn (mut a: Arena): T -> ...)` — confined deterministic memory scope where allocated `MemoryBuffer`s are `borrowed` from `a`, statically rejecting use-after-close escapes at compile time (generalizing `BIP018` §3.1).
  - `toCString(s: string, mut arena: Arena)` / `fromCString(buf: ByteSlice): string?` (null-terminated UTF-8 helpers using `std/text`).
  - `FfiError` (`record (kind: FfiErrorKind, symbol: string, message: string)`).
- **Target-specific submodules (compile-time target-gated):**
  - **`std/ffi/c`** *(JVM typed API stub under JDK 21 per `BIP051-D25`, wired to direct `java.lang.foreign` FFM in `BIP018-P2`; Native & `ESP32` via future `BIP050-P3`; generalizes `BIP018-P2`'s `std/foreign` and settles `BIP050-Q3` via `BIP051-D20`)*:
    - **Static C symbol bindings (`axiom native.c.<sym>`):** Zero-grammar-change compile-time C declarations mirroring `BIP025-D9`'s `axiom wasm.<mod>.<name>` by prefixing the backend family (`BIP051-D20`), emitting `extern "C"` declarations linked against `cosmopolitan.a` / ESP-IDF on `NATIVE` and `NATIVE_NOGC` (`ESP32`, where no `dlopen` exists!) and optionally lowering to cached JDK FFM downcall `MethodHandle`s once `BIP018-P2` lands, sharing `ByteSlice`/`MemoryBuffer`/`Ptr of T` for safe buffer marshaling (`const char*`, `uint8_t*`).
    - **Dynamic library loading (`Library.open(name)`, `lib.lookup(symbol, signature)`):** Hosted-OS runtime loading (`cosmo_dlopen`/`cosmo_dlsym`/`cosmo_dltramp` on `NATIVE` per `BIP050-D8`, direct FFM `SymbolLookup` in `BIP018-P2`, throwing `FfiError(UNSUPPORTED)` in `BIP051-I6` on JDK 21), compile-time gated out on `NATIVE_NOGC` / `ESP32`.
    - C scalar aliases (`c_char`, `c_short`, `c_int`, `c_long`, `c_size`, `c_float`, `c_double`), `Ptr of T`, and `StructLayout`.
  - **`std/ffi/jvm`** *(JVM only)*: explicit conversion & interop helpers (`toJavaList`, `toJavaMap`, `classForName`, `asFunctional`) for callers crossing between portable Babble code and JVM libraries.
  - **`std/ffi/js`** *(`wasm-js` only)*: structured host interop over `BIP025-D9` (`axiom wasm.<mod>.<name>`), `JsValue` opaque handle, zero-copy `Int32Array`/`Uint8Array`/`Float64Array` buffer exchange, and JS string interop.
  - **`std/ffi/wasi`** *(reserved for future `wasm-wasi` per `BIP025-D8`)*: WASI Component Model / WIT boundary helpers once WasmGC Canonical ABI stabilizes.

### 7.7 `std/sys` (Layer 2 — System & Runtime Abstractions)

- **Runtime & memory SPI:**
  - `SystemAllocator` (implements `std/atoms.Allocator`, returning off-heap `unique MemoryBuffer` views backed by FFM `Arena` on JVM 22+, `malloc`/`free` on Native, and `byte[]` on `wasm-bare`), `BumpArena` (fast linear bump allocator over a `MemoryBuffer`), `RuntimeInfo` (`record (target: string, os: string, arch: string, cpuCount: int)`), `runtimeInfo(): RuntimeInfo`.
  - Optional cycle-collection hint (`sys.collectCycles()` — no-op/hint on JVM & WasmGC, invokes `BIP050-D3`'s `thread_local` trial-count cycle collector on `!kIsAcyclic` `mut shared` objects on Native, absent on `-gc none`). Low-level object allocation remains in `BIP050`'s `babble_rt.hpp` runtime header rather than through managed `array of byte` allocations.
- **Host capabilities + ambient defaults:**
  - `Env` interface (`get(name: string): string?`, `all(): map of (string, string)`), ambient `sys.env`.
  - `sys.args: frozen list of string` (command-line arguments).
  - `Process` interface (`exit(code: int): nothing`, `exec(cmd: list of string, ...): ProcessResult`), ambient `sys.process`.
  - `Rng` (pure deterministic SplitMix64/Xoshiro256** PRNG using `BIP051-I0` 64-bit bitwise ops, working on every target including `wasm-bare`) + `Lcg32` (deterministic 32-bit LCG replacing `examples/raytracer/core/rng.ba` while preserving `examples/raytracer/assets/scene.ppm` byte-for-byte per `BIP051-D23`) + `sys.secureRandomBytes(n: int): unique array of byte` (`io volatile`).
  - `SysError` (`record (kind: SysErrorKind, code: int, message: string)`).

### 7.8 `std/time` (Layer 2 — Pure Value Types + Clock Capability)

- **Pure immutable `record`s (work on every target including `wasm-bare`, `Send & Sync`):**
  - `Duration` (`record (nanos: long)`): factories `Duration.nanos(n)`, `Duration.micros(n)`, `Duration.millis(n)`, `Duration.seconds(n)`, `Duration.minutes(n)`, `Duration.hours(n)`; operators `+`, `-`, `*`, `//`, `<`/`<=`/`>`/`>=`; accessors `inMillis()`, `inSeconds()`, `isZero()`, `isNegative()`.
  - `Instant` (`record (monotonicNanos: long)`): `a.since(b): Duration`, `a.plus(d: Duration): Instant`, `Comparable of Instant`.
- **Capability interface + ambient default:**
  - `Clock` interface (`now(): Instant`, `epochMillis(): long`, `sleep(d: Duration): null`), ambient `time.clock` (`io volatile`), plus pure `FakeClock` for deterministic tests.

### 7.9 `std/io` (Layer 3 — Streams, Paths & Filesystem)

- **Pure portable interfaces & in-memory implementations (`wasm-bare`-safe):**
  - `Reader` (`read(mut buf: array of byte, offset: int = 0, len: int = buf.size() - offset): int`, returns `0` at EOF).
  - `Writer` (`write(buf: array of byte, offset: int = 0, len: int = buf.size() - offset): int`, `flush(): null`).
  - `Seeker` (`seek(offset: long, whence: int): long`).
  - `BufferedReader` (`readLine(): string?`, `lines(): Seq of string`, `readAllText(): string`), `BufferedWriter` (`writeString(s: string)`, `writeLine(s: string)`).
  - `BytesReader`, `BytesWriter` (in-memory `Reader`/`Writer` over `array of byte`).
  - Stream utilities: `copy(src: Reader, mut dst: Writer, bufSize: int = 8192): long`, `readAllBytes(src: Reader): unique array of byte`, `readAllText(src: Reader): string`, `using(unique res: R, f)`.
  - `Path` (`record (raw: string)`): pure cross-platform path operations (`join`, `parent(): Path?`, `fileName(): string?`, `extension(): string?`, `withExtension(ext)`, `isAbsolute()`, `normalize()`).
- **Filesystem capability `Fs` + ambient defaults (target-gated on `wasm-bare` / browser):**
  - `Fs` interface (`openRead(p: Path | string): unique FileReader`, `openWrite(p: Path | string, append: bool = false): unique FileWriter`, `readBytes`, `readText`, `writeBytes`, `writeText`, `exists`, `isFile`, `isDir`, `listDir`, `mkdir(): bool` (atomic, `false` when the name is taken), `mkdirs`, `remove`, `rename`, `stat(): Metadata`).
  - Ambient host instances: `fs: Fs`, `stdin: Reader`, `stdout: Writer`, `stderr: Writer`, plus convenience shorthands `readText(p, fs: Fs = fs)` and `writeText(p, s, fs: Fs = fs)`.
  - `IoError` (`record (kind: IoErrorKind, message: string, path: string? = null)`).

### 7.10 `std/net` (Layer 3 — Networking)

- **Pure portable value types (`wasm-bare`-safe):**
  - `IpAddr` (`Ipv4` / `Ipv6` `record`s, `IpAddr.parse(s: string): IpAddr?`), `SocketAddr` (`record (host: string, port: int)`), `Url` (`record (scheme: string, host: string, port: int?, path: string, query: string?, fragment: string?)`, `Url.parse(s: string): Url?`).
- **Socket capabilities + ambient default (JVM / Native / WASI; compile-time gated on `wasm-js` & `wasm-bare` per `BIP051-D24`):**
  - `TcpStream` (implements `io.Reader & io.Writer & Closer`, plus `peerAddr()`, `setReadTimeout(d: time.Duration?)`).
  - `TcpListener` (implements `Closer`, `accept(): unique TcpStream`, `localAddr()`).
  - `UdpSocket` (implements `Closer`, `sendTo`, `recvFrom`).
  - `Net` capability interface (`connect(addr, timeout: time.Duration? = null): unique TcpStream`, `listen(addr): unique TcpListener`, `bindUdp(addr): unique UdpSocket`, `resolve(host: string): list of IpAddr`), ambient `net.net`.
- **Portable minimal `HttpClient` capability (works on JVM via `java.net.http`, Native, and `wasm-js` via JSPI `fetch()` with automatic Node.js `worker_threads` + `Atomics.wait` sync fallback requiring zero experimental flags on Node 24+ per `BIP051-D24`):**
  - `HttpRequest` / `HttpResponse` (`status: int`, `headers: map of (string, string)`, `body: io.Reader`, `text(): string`, `bytes(): unique array of byte`), `HttpClient` interface (`send(req: HttpRequest): unique HttpResponse`, `get(url: string): unique HttpResponse`), ambient `net.http`.
  - `NetError` (`record (kind: NetErrorKind, message: string, addr: string? = null)`).

### 7.11 `std/parallel` (Layer 3 — Structured Data Parallelism)

Fully specified in [bip043_parallelism.md](bip043_parallelism.md): `map`, `filter`, `reduce` (requiring `associative`), `forEach`, `fill`, `mapInPlace`, `forEachMut`, aligned symmetrically with `std/func`'s top-level combinators and `std/sys`'s `runtimeInfo().cpuCount`.

---

## 8. Compiler, Optimizer & Runtime Touchpoints

|                                                              Subsystem / File                                                              |                                                                                                                                                                                                                                       Planned Change                                                                                                                                                                                                                                       |
|--------------------------------------------------------------------------------------------------------------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `src/main/antlr4/.../Babble.g4` & `Formatter`                                                                                              | Add native C/Java bitwise operators (`~`, `<<`, `>>`, `>>>`, `&`, `^`, `|`) and compound assignments (`&=`, `|=`, `^=`, `<<=`, `>>=`, `>>>=`) with Java/C precedence and a pure-`SLL` layered pattern subrule preserving `match` OR-patterns (`BIP051-I0`, `BIP051-D21`); make `io` a pure-`SLL` contextual keyword (`BIP051-I1`, `BIP051-D13`, valid as `def`/parameter name, expression identifier, and `typeName` qualifier while preserving `fn io` / `init io` / `axiom ...: fn io`). |
| `Operators`, `OperatorTypes`, `Interpreter`, `HirExpr`, `HirBuilder`, `HirConstFolder`, `HirSccpBounds`, `JvmOpEmitter`, `WasmFuncEmitter` | Type-check, interpret, constant-fold, bound-propagate, and lower integral & non-short-circuiting `bool` bitwise ops (`BIP051-I0`, `BIP051-D21`) plus overloadable class operator methods (`bitAnd`, `bitOr`, `bitXor`, `bitNot`, `shl`, `shr`, `ushr`) to single JVM/Wasm instructions.                                                                                                                                                                                                    |
| `org.babblelang.runtime.Module`                                                                                                            | Add `isStdPath(String)` and `isBabbleModulePath(String)` (`endsWith(".ba") \|\| isStdPath`); refactor all 11 `.endsWith(".ba")` sites across analysis, compiler, runtime, and Wasm to call it.                                                                                                                                                                                                                                                                                             |
| `org.babblelang.runtime.Implicits` & `Launcher`                                                                                            | Bind `STDERR` alongside `STDOUT` (`BIP051-D19`, `BIP051-D22`); auto-import `std/atoms` into the implicit prelude; resolve statically bundled `std/...` module keys in `Launcher.JarModules`.                                                                                                                                                                                                                                                                                               |
| `org.babblelang.analysis.CompilationTarget`                                                                                                | Add `cliName()` and `overlaySuffixes()` covering `JVM`, `WASM_JS`, `WASM_BARE` (extensible to `WASM_WASI`, `NATIVE`, `NATIVE_NOGC` in `BIP050`); include target in module cache keys.                                                                                                                                                                                                                                                                                                      |
| `org.babblelang.backend.wasm.WasmPortabilityChecker`                                                                                       | Target-gated portability gate enforcing target-gated `std/...` modules/exports and allowlisting `Integer`/`Long`/`Float`/`Double` bit/IEEE-754 intrinsics lowered by `WasmCoreEmitter` (reusable for future `BIP050-P1` and `BIP062`'s `DiagnosticRenderer`).                                                                                                                                                                                                                              |
| `org.babblelang.engine.StdModuleSource` *(new)*                                                                                            | Composes primary `ModuleSource`, `babble.path` (`-I`) roots, and embedded `ClassPathModuleSource("org/babblelang/std")`, probing `CompilationTarget.overlaySuffixes()`, normalizing canonical `ModuleId` (`std/<path>`), supporting non-relative user `.ba` fallback (`BIP051-D14`), feeding resolved overlay bytes into future Build IDs (archived `BIP049` §7), enforcing `--no-std-override`, and supporting test-only `-Dbabble.std.forcePortable=true`.                               |
| `org.babblelang.Main` & `BabbleScriptEngine`                                                                                               | Add `-I <dir>` / `-path <dirs>` / `-Dbabble.path` / `MODULE_PATH` attribute and `--no-std-override`; pass active `CompilationTarget` into `ModuleSource` / `EvalModules` / `compileProgram` / `compileProgramToHir`.                                                                                                                                                                                                                                                                       |
| `src/main/resources/org/babblelang/std/` *(new)*                                                                                           | Houses all `.ba` and target-overlay `*.jvm.ba` / `*.wasm.ba` / `*.wasm-js.ba` / `*.wasm-bare.ba` (and future `*.native.ba` / `*.native-nogc.ba`) standard library sources, keeping every `.ba` file well below the 1,250-line soft ceiling.                                                                                                                                                                                                                                                |
| `org.babblelang.opt.hir.HirPipelineLifter` (+ `HirStdFuncLifter`)                                                                          | Extend lifting (`BIP042` seam) to recognize `std/func` `Seq` fluent chains in addition to lowered loops (`BIP051-I3`).                                                                                                                                                                                                                                                                                                                                                                     |
| `org.babblelang.wasm.WasmCoreEmitter` & `WasmJsGlueGen`                                                                                    | Lower `Integer`/`Long`/`Float`/`Double` bit & IEEE-754 intrinsics (`CLZ`/`CTZ`/`POPCNT`/`ROTL`/`ROTR`/`REINTERPRET`/`TRUNC`) to single Wasm instructions (`BIP051-I2`); emit lazy/optional `babble_sys`/`babble_time`/`babble_io`/`babble_net` JS glue including JSPI `fetch()` + Node `worker_threads`/`Atomics.wait` HTTP sync fallback (`BIP051-I5`, `BIP051-D24`).                                                                                                                     |
| `org.babblelang.wasm.WasmListOpsGen` / `WasmMapSetOpsGen` / `WasmCollectionOpsGen`                                                         | Auto-link pure-Babble `std/collections` core implementations into Wasm programs (tree-shaken by Wasm DCE) and delete all 2,934 LOC of hand-emitted WasmGC collection bytecode once 100% `.batest.md` parity is verified (`BIP051-I4`).                                                                                                                                                                                                                                                     |
| `org.babblelang.compiler.Babblec` & `RuntimeShaker`                                                                                        | Compile and tree-shake statically resolved `std/...` modules (including `babble.path` overrides) into standalone JVM jars and `.wasm` binaries without enlarging `babble-runtime.jar` (`RuntimeBoundaryTestCase` preserved).                                                                                                                                                                                                                                                               |
| `StdContractTestCase` *(new)*                                                                                                              | Verifies 4-layer acyclicity (`BIP051-D1`), `TypedModuleSummary` parity (exports, types, nullability, `BIP016` effects, algebraic traits, `BIP047` bounds) across every target overlay of every portable `std/...` module, plus `FormatterTestCase` & `ParserGrammarTestCase` pure-`SLL` checks.                                                                                                                                                                                            |

---

## 9. Design Decisions (`BIP051-D1`–`D25`)

All design questions (`BIP051-Q1`–`Q4` and follow-up implementation forks) are settled:

- **`BIP051-D1` (4-layer strictly acyclic 11-module DAG):** `Layer 0` (`std/atoms`) → `Layer 1` (`std/math`, `std/text`, `std/collections`, `std/func`) → `Layer 2` (`std/ffi` + `c`/`jvm`/`js`/`wasi`, `std/sys`, `std/time`) → `Layer 3` (`std/io`, `std/net`, `std/parallel`). Layers 0–1 have zero host dependencies and run on `wasm-bare`.
- **`BIP051-D2` (Perceus + ORC cycle-GC runtime model & `MemoryBuffer`/`Allocator` SPI):** Heap object allocation and reclamation are compiler-managed (host GC + FBIP on JVM/WasmGC; `BIP050` Perceus `unique` drop/FBIP + acyclic RC + ORC cycle-GC fallback or `-gc none` on Native). User-facing `MemoryBuffer` and `Allocator` SPI interfaces live in `std/atoms` (backed zero-copy by FFM `MemorySegment`, native `{ ptr, len }`, or `byte[]` — never forcing off-heap buffers through managed `array of byte`), strictly separate from `BIP050`'s C-ABI `babble_alloc` shim.
- **`BIP051-D3` (`import("std/...")` slash syntax):** Standard library modules are imported via `import("std/<path>")` without `.ba`, unified via `Module.isBabbleModulePath(name)` across all 11 compiler/runtime touchpoints, avoiding any collision with JVM dot-separated Java packages (`BIP005-D5`).
- **`BIP051-D4` (Static target-overlay resolution, OS-neutral Native PAL & contract verification):** `StdModuleSource` resolves `import("std/foo")` statically at compile time via `CompilationTarget.overlaySuffixes()` (including `NATIVE` and `NATIVE_NOGC`, with Native overlays staying OS-neutral via `BIP050`'s `libbabble_rt.a` C PAL), preserves a single canonical `ModuleId` (`std/foo`) for types and `BIP062` stack traces, feeds resolved overlay bytes into future Build IDs (archived `BIP049` §7), and enforces `TypedModuleSummary` parity via `StdContractTestCase`.
- **`BIP051-D5` (`babble.path` override precedence):** User-configured `babble.path` (`-I`) roots are probed before embedded `org/babblelang/std/` resources so custom/embedded/bare-metal runtimes (e.g. future `BIP050-P5` `ESP32`) can override `std/...` cleanly (with opt-in `--no-std-override` lock-down for untrusted hosts).
- **`BIP051-D6` (`std/atoms` as implicit prelude):** `std/atoms` is auto-imported as the language prelude; all Layer 1–3 modules require explicit `import("std/...")`.
- **`BIP051-D7` (Hybrid capability interfaces + ambient defaults):** Host subsystems expose pure capability interfaces (`Reader`, `Writer`, `Fs`, `Clock`, `Net`, `Env`, `Process`) plus `io`-marked ambient defaults (`fs: io.Fs = io.fs`) that compile-time gate on unsupported targets.
- **`BIP051-D8` (Tiered error model):** `T?` (`nothrow`) for expected absence/parsing/lookup (zero error-return overhead under `BIP050` §6.2); structured `BIP028` Babble `record` exceptions (`IoError`, `NetError`, `SysError`, `FfiError`, tracked by absence of `nothrow`, with no user `.stackTrace()` per `BIP062-D5`) for operational failures; runtime exceptions for programmer bugs/bounds.
- **`BIP051-D9` (Synchronous-looking capability I/O):** No `async`/`await` function coloring; blocking APIs scale via virtual threads on JVM (`BIP018`), OS/green threads on Native, and JSPI / target-gating on WebAssembly.
- **`BIP051-D10` (Hybrid acyclic `std/collections`):** Core collection interfaces stay in `std/atoms` with zero-wrapper `java.util.*` identity on JVM (`BIP011`), while **statically acyclic, parent-pointer-free** pure-Babble implementations (zero ORC cycle-collector overhead under future `BIP050-P4`, `-gc none` Level A compatible under `BIP050-P5`, backing Wasm/future Native and retiring 2,934 LOC of Wasm collection codegen) plus richer structures (`Deque`, `PriorityQueue`, `BitSet`, `LruCache`, `sort`) live in `std/collections`.
- **`BIP051-D11` (Unified `std/func` + `BIP042` fusion):** `std/func` provides both lazy fluent `Seq of T` pipelines and top-level helpers (`map`, `filter`, `reduce`, `zip`, …) symmetric with `std/parallel`, using `BIP017` `fn calling f` and lifting directly into `BIP042` `PIPE_*` E-graph fusion at `-O2`.
- **`BIP051-D12` (Layered `std/ffi`):** Target-neutral `ByteSlice`/`MemoryBuffer`, endian codecs, and `borrowed` `withArena` live in `std/ffi`; ABI-specific bridges live in target-gated `std/ffi/c` (intended to unify static `BIP050-P3` C bindings with hosted-OS dynamic `Library.open` and subsuming `BIP018`'s `std/foreign`), `std/ffi/jvm`, `std/ffi/js`, and `std/ffi/wasi`.
- **`BIP051-D13` (Contextual `io` keyword in `Babble.g4`):** Keep `"std/io"` as the module path and make `io` a pure-`SLL` contextual keyword in `Babble.g4` (valid as `def`/parameter name, expression identifier, and `typeName` qualifier while preserving `fn io` / `init io` / `axiom ...: fn io`), so `def io = import("std/io")` and `fs: io.Fs = io.fs` parse directly.
- **`BIP051-D14` (`BIP051-Q4` → `babble.path` scope for user `.ba` libraries):** For non-relative `.ba` imports (not starting with `./`, `../`, or `/`), probe relative to the importer first and then fall back to `babble.path` (`-I`) roots left-to-right, completing `BIP005-D5` alongside `std/...` overrides.
- **`BIP051-D15` (`BIP051-Q1` → Closed enum-pattern error kinds):** `IoErrorKind`, `NetErrorKind`, `SysErrorKind`, and `FfiErrorKind` are closed `BIP040` `private init` classes with static singleton constants (e.g., `io.IoErrorKind.NOT_FOUND`), giving compile-time typo safety, human-readable `toString()`, and 100% source-compatible upgrade when native Babble `enum`s (`BIP038-D3`) land.
- **`BIP051-D16` (`std/math` bit-exact `fdlibm` / `StrictMath` determinism):** `std/math` guarantees bit-for-bit `fdlibm`/`StrictMath` determinism by default across JVM (`java.lang.StrictMath`), Wasm (pure-Babble `fdlibm`), and Native (`fdlibm`), ensuring identical `.batest.md` and raytracer outputs across every OS and CPU.
- **`BIP051-D17` (`std/collections` fail-fast `modCount` policy):** Pure-Babble `std/collections` tracks `var modCount: int` and checks concurrent modification in `interpret`, `-O0`, `-O1`, and `-dbg` builds, while `-O2` elides `modCount` checks for peak throughput (and `HirEffectAnalysis` can additionally prove checks dead soundly when a loop body does not mutate the collection).
- **`BIP051-D18` (`BIP051-Q3` → JVM `std/collections` aliasing):** `std/collections.jvm.ba` aliases `ArrayList`, `LinkedHashSet`, `LinkedHashMap`, `TreeSet`, and `TreeMap` directly to `java.util.*` so JVM exposes one canonical class per type; CI tests the portable pure-Babble `std/collections.ba` on JVM via a test-only `-Dbabble.std.forcePortable=true` flag.
- **`BIP051-D19` (`BIP051-Q2` → `print`/`println`/`STDOUT`/`STDERR` home):** Keep `print`, `println`, `STDOUT`, and `STDERR` in `std/atoms` permanently for zero-ceremony teaching/REPL/script ergonomics and backwards compatibility, while `std/io` provides structured `io.stdin`, `io.stdout`, and `io.stderr` `Reader`/`Writer` handles.
- **`BIP051-D20` (Static C FFI namespace — settles `BIP050-Q3` namespace):** Standardize static C symbol bindings on `axiom native.c.<sym>`, mirroring `BIP025-D9`'s `axiom wasm.<mod>.<name>` symmetrically by prefixing the backend family (`native`).
- **`BIP051-D21` (Native C/Java bitwise operators in `BIP051-I0`):** Rather than exposing bitwise operations only through helper functions, add standard C/Java bitwise operators (`~`, `<<`, `>>`, `>>>`, `&`, `^`, `|`) and compound assignments (`&=`, `|=`, `^=`, `<<=`, `>>=`, `>>>=`) to `Babble.g4` with Java/C precedence (`~` > `*`/`/`/`//`/`mod` > `+`/`-` > `<<`/`>>`/`>>>` > `<`/`<=`/`==`/`!=`/`>`/`>=` > `&` > `^` > `|` > `not` > `and` > `or`), using a pure-`SLL` layered pattern-expression subrule so `match` OR-patterns (`case 1 | 2`) continue working unchanged (parentheses are required for bitwise-OR inside `case` arms and after `as`/`is`). Bitwise ops support integral types (`byte`/`short`/`int` → `int`, `long` → `long`, shift RHS masked by 31/63 like JVM/Wasm) **and** non-short-circuiting `bool` for `&`/`|`/`^` (matching Java), plus overloadable class operator methods (`bitAnd`, `bitOr`, `bitXor`, `bitNot`, `shl`, `shr`, `ushr`) so `BitSet` and user classes can overload them.
- **`BIP051-D22` (`std/atoms` zero-wrapper protocol aliases & auto-imported prelude):** Auto-import `std/atoms` directly into the implicit prelude: `Iterable`, `Iterator`, `Comparable`, `Comparator`, and `Appendable` alias the existing zero-wrapper portable JVM/Wasm protocol types (`java.lang.Iterable`, `java.util.Iterator`, `java.lang.Comparable`, `java.util.Comparator`, `java.lang.Appendable`), while `Closer`, `MemoryBuffer`, and `Allocator` are pure-Babble interfaces (also re-exported by `import("std/atoms")`), and `STDERR` is bound alongside `STDOUT` in `Implicits` and `Launcher`.
- **`BIP051-D23` (`std/sys.Rng` + `std/sys.Lcg32` & raytracer `scene.ppm` preservation):** Ship SplitMix64/Xoshiro256** as `std/sys.Rng` alongside a deterministic 32-bit `std/sys.Lcg32` (replacing `examples/raytracer/core/rng.ba`) so `examples/raytracer/assets/scene.ppm` stays 100% byte-identical without regenerating the golden image.
- **`BIP051-D24` (`std/net.wasm-js.ba` JSPI + Node sync fallback & socket gating):** `std/net.wasm-js.ba` backs `HttpClient` via WebAssembly JSPI (`WebAssembly.Suspending` + `fetch()`) when available and automatically falls back on Node 24+ to an inline `worker_threads` + `SharedArrayBuffer`/`Atomics.wait` sync bridge around `fetch()` (zero experimental CLI flags in CI), while statically gating out raw TCP/UDP sockets on `wasm-js`.
- **`BIP051-D25` (`std/ffi/c.jvm.ba` typed API stub on JDK 21):** Because Babble compiles against `<maven.compiler.release>21</maven.compiler.release>` and CI runs JDK 21, `std/ffi/c.jvm.ba` ships the full typed API (`c_char`..`c_double`, `Ptr of T`, `StructLayout`, `Library`) with runtime calls throwing `FfiError(UNSUPPORTED)` on JVM until `BIP018-P2` wires direct `java.lang.foreign` FFM.

---

## 10. Implementation Plan (`BIP051-I0`–`I6`) & Verification

### 10.1 Phased Rollout

`BIP051` is executed sequentially on a single feature branch (`bip051-standard-library`) with committed, verified checkpoints after each phase:

```mermaid
flowchart LR
    P0["BIP051-I0\nNative Bitwise Ops\n(~, <<, >>, >>>, &, ^, |)\n+ compound assigns + methods"]
    P1["BIP051-I1\nContextual io, isBabbleModulePath,\nCompilationTarget overlays,\nStdModuleSource, babble.path (-I),\nStdContractTestCase"]
    P2["BIP051-I2\nstd/atoms prelude,\nstd/math (fdlibm/StrictMath),\nstd/text, raytracer math.ba"]
    P3["BIP051-I3\nstd/func (Seq + helpers)\n& BIP042 HirPipelineLifter\n-O2 fusion"]
    P4["BIP051-I4\nstd/collections (acyclic)\n& Wasm collection unification\n(retire 2,934 LOC Wasm*OpsGen)"]
    P5["BIP051-I5\nstd/sys (Rng + Lcg32),\nstd/time, std/io, std/net\n(JVM + wasm-js/wasm-bare)"]
    P6["BIP051-I6\nstd/ffi core (ByteSlice,\nwithArena) + ffi/jvm,\nffi/js, ffi/c stub"]

    P0 --> P1 --> P2 --> P3 --> P4 --> P5 --> P6
```

- **`BIP051-I0` — Native Bitwise Operators (`BIP051-D21`):**
  - *Grammar & Formatter:* Add `~`, `<<`, `>>`, `>>>`, `&`, `^`, `|`, and `&=`, `|=`, `^=`, `<<=`, `>>=`, `>>>=` to `Babble.g4` with Java/C precedence and a pure-`SLL` layered pattern subrule preserving `match` OR-patterns (`case 1 | 2`); update `Formatter` (`~x` unary spacing, binary/compound spacing, line continuations) and `BabbleSession.classify`.
  - *Analysis, Runtime & Backends:* Support integral types (`byte`/`short`/`int` → `int`, `long` → `long`, shift RHS masked by 31/63) and non-short-circuiting `bool` for `&`/`|`/`^`, plus class operator methods (`bitAnd`, `bitOr`, `bitXor`, `bitNot`, `shl`, `shr`, `ushr`) across `Operators`, `OperatorTypes`, `Interpreter`, `HirExpr`, `HirBuilder`, `HirCanonicalPrinter`, `HirVerifier`, `HirPurity`, `HirEffectAnalysis`, `HirConstFolder`, `HirSccpBounds` (sound mask/unsigned-shift bounds), `JvmOpEmitter`/`ControlAndOpEmitter`, and `WasmFuncEmitter`.
  - *Specs:* `src/test/batest/expressions/bitwise_operators.batest.md` across all 4 JVM modes and Wasm 3.0.
- **`BIP051-I1` — Resolution, Contextual `io`, Overlays & `babble.path` Infrastructure (`BIP051-D3`–`D5`, `BIP051-D13`–`D14`):**
  - *Contextual `io`:* Add `ident: ID | IO;` in `Babble.g4` for `defExpression`, params, `selector`, `typeName`, `axiomTarget`, `for`/`catch`/`else`/pattern bindings, and `callingClause` while keeping `fn io`/`init io`/`axiom ...: fn io` unambiguous pure `SLL`; update AST `.ID()` readers.
  - *Unified classification & overlays:* Add `Module.isStdPath` / `Module.isBabbleModulePath` and refactor all 11 `.endsWith(".ba")` sites; reject `import("std/foo.ba")` with a hint; add `CompilationTarget.cliName()` and `overlaySuffixes()`.
  - *`StdModuleSource` & CLI/AOT:* Build `StdModuleSource` (`babble.path` `-I` override precedence + non-relative user `.ba` fallback + embedded `ClassPathModuleSource("org/babblelang/std")` + canonical `std/<path>` `ModuleId.displayName()` + `--no-std-override` + test-only `-Dbabble.std.forcePortable=true`), wire target-aware caching into `BabbleScriptEngine`, `-I`/`-path`/`--no-std-override` into `Main`/`Babblec`/`FileModuleCompiler`, and statically bundled `std/...` lookup into `Launcher.JarModules` + `RuntimeShaker`.
  - *Contract & specs:* Add `StdContractTestCase` (4-layer acyclicity, `TypedModuleSummary` parity, `SLL` & formatter checks across `src/main/resources/org/babblelang/std/`), `src/test/batest/modules/contextual_io.batest.md`, `src/test/batest/modules/std_resolution.batest.md`, and `ModuleSourcesTestCase`/`BabblecTestCase` coverage.
- **`BIP051-I2` — `std/atoms`, `std/math` & `std/text` (`BIP051-D6`, `BIP051-D16`, `BIP051-D19`, `BIP051-D22`):**
  - *`std/atoms`:* Create `std/atoms.ba` / `atoms.jvm.ba` (`Closer`, `MemoryBuffer`, `Allocator` interfaces + zero-wrapper aliases for `Iterable`, `Iterator`, `Comparable`, `Comparator`, `Appendable`), auto-import into the implicit prelude, and bind `STDERR` alongside `STDOUT` in `Implicits`/`Launcher`.
  - *Wasm bit/IEEE-754 intrinsics & `std/math`:* Lower `Integer`/`Long`/`Float`/`Double` bit/IEEE-754 intrinsics (`CLZ`/`CTZ`/`POPCNT`/`ROTL`/`ROTR`/`REINTERPRET`/`TRUNC`) in `WasmCoreEmitter` (allowlisted in `WasmPortabilityChecker`); enrich `StrictMath` curated axioms; implement `std/math.ba`, `math.jvm.ba`, `math.wasm.ba`, and `internal/fdlibm.ba` (bit-exact `fdlibm` verified against `StrictMath`); replace `examples/raytracer/core/math.ba` with direct `std/math` imports and verify byte-identical `examples/raytracer/assets/scene.ppm`.
  - *`std/text`:* Implement `std/text.ba` / `text.jvm.ba` (`StringBuilder`, `encodeUtf8`/`encodeUtf8Into`/`decodeUtf8`/`decodeUtf8Lossy`, `nothrow` `parse*`, `join`/`repeat`/`padLeft`/`padRight`/`formatIntInto`, ASCII predicates, hex/base64 codecs).
- **`BIP051-I3` — `std/func` & `BIP042` Pipeline Lifting (`BIP051-D11`):**
  - Implement `std/func.ba` (`Seq of T` lazy fluent pipelines + top-level helpers symmetric with `std/parallel`, using `BIP017` `fn calling f` and `BIP007` algebraic traits).
  - Extend `HirPipelineLifter` (with helper `HirStdFuncLifter`) at its `BIP042` seam so fluent `func.seq(...)` chains lift directly into zero-allocation `PIPE_*` E-graph loops at `-O2` across both JVM and WebAssembly 3.0, locked with `hir` and `wat` goldens in `src/test/batest/compiler/std_func_fusion.batest.md`.
- **`BIP051-I4` — `std/collections` & Wasm Collection Unification (`BIP051-D10`, `BIP051-D17`, `BIP051-D18`):**
  - Implement statically acyclic, parent-pointer-free `ArrayList`, `LinkedHashSet`, `LinkedHashMap`, `TreeSet`, `TreeMap` (split cleanly across `std/collections.ba` and `std/internal/col_*.ba`, each `< 1,250` LOC, with `modCount` fail-fast concurrent modification checks), plus `Deque`, `PriorityQueue`, `BitSet` (overloading `bitAnd`/`bitOr`/`bitXor`), `LruCache`, and `sort`/`sortBy`/`sortArray`/`binarySearch`/`reverse`/`swap`/`fill`/`copyOf`.
  - Alias core collections to `java.util.*` in `std/collections.jvm.ba` while testing portable `collections.ba` on JVM via `-Dbabble.std.forcePortable=true` and randomized Layer 4 differential fuzzing (`StdDifferentialPropertyTestCase`, 4,900+ ops vs `java.util.*`).
  - *(Deferred internal Wasm optimization)* Built-in literal `list()`..`sortedmap()` codegen in `WasmCollectionOpsGen` remains intact until Wasm module-level IR caching lands so the 1,000+ Wasm `.batest.md` suite stays fast; all `std/collections` classes compile natively on JVM, `wasm-js`, and zero-import `wasm-bare`.
- **`BIP051-I5` — `std/sys`, `std/time`, `std/io` & `std/net` (`BIP051-D7`–`D9`, `BIP051-D15`, `BIP051-D23`, `BIP051-D24`):**
  - Implement Layer 2–3 capability interfaces, closed `BIP040` `*ErrorKind` + `*Error` records, pure value records (`Duration`, `Instant`, `Path`, `IpAddr`, `SocketAddr`, `Url`, `HttpRequest`, `HttpResponse`), in-memory streams (`BytesReader`/`BytesWriter`/`BufferedReader`/`BufferedWriter`), `std/io.using`, `std/sys.Rng` (SplitMix64/Xoshiro256**) + `std/sys.Lcg32` (replacing `examples/raytracer/core/rng.ba` with byte-identical `scene.ppm`).
  - Implement JVM overlays (`java.nio.file`, `java.net`, `java.net.http`, `ProcessBuilder`, `SecureRandom` + curated axioms), `wasm-js` overlays (lazy `babble_sys`/`babble_time`/`babble_io`/`babble_net` bindings in `WasmJsGlueGen`, sync `node:fs`, JSPI `fetch()` + Node `worker_threads`/`Atomics.wait` HTTP sync fallback, raw sockets statically gated out), and `wasm-bare` overlays (pure types/interfaces only).
- **`BIP051-I6` — `std/ffi` Core & Target Submodules (`BIP051-D12`, `BIP051-D20`, `BIP051-D25`):**
  - Implement portable `std/ffi.ba` (`FfiErrorKind`, `FfiError`, `ByteSlice` with LE/BE endianness codecs using `BIP051-I0` bitwise ops, `borrowed`-enforced `Arena`/`withArena`, `toCString`/`fromCString`).
  - Implement target-gated `std/ffi/jvm.jvm.ba`, `std/ffi/js.wasm-js.ba` (structured wrapper over `BIP025-D9`), and `std/ffi/c.jvm.ba` (typed API stub throwing `FfiError(UNSUPPORTED)` on JDK 21 until `BIP018-P2` wires direct `java.lang.foreign` FFM; `std/ffi/wasi` follows once `[CM-GC]` stabilizes).

### 10.2 4-Layer Unit Test Strategy & Verification Criteria

`BIP051` is verified by a 4-layer testing pyramid matching `src/test/AGENTS.md`:

1. **Layer 1 — `.batest.md` specification & soundness suites (`src/test/batest/`):**
   - Portable language and library specs (`expressions/bitwise_operators.batest.md`, `modules/contextual_io.batest.md`, `modules/std_resolution.batest.md`, `std/std_math.batest.md`, `std/std_text.batest.md`, `std/std_func.batest.md`, `std/std_collections.batest.md`, `std/std_sys.batest.md`, `std/std_time.batest.md`, `std/std_io.batest.md`, `std/std_net.batest.md`, `std/std_ffi.batest.md`), automatically checked across `interpret`, `-O0`, `-O1`, `-O2`, WebAssembly 3.0, pure-`SLL`, and formatter idempotence (`< 400` code chars per case).
   - `-O2` HIR fusion goldens (`compiler/std_func_fusion.batest.md`) locking zero-allocation `Seq` pipeline fusion and `R6` range clamping.
   - Adversarial soundness specs (`soundness/bitwise_soundness.batest.md`, `soundness/std_capabilities_soundness.batest.md`, `soundness/std_ffi_soundness.batest.md`) asserting static rejection of `io.using` and `ffi.withArena` `borrowed` escapes, use-after-move, sealed `ErrorKind` forgery, and bitwise boundary traps.
2. **Layer 2 — Contract & Portable-vs-JVM Parity suites (`StdContractTestCase`, `StdPortableParityTestCase`):**
   - `StdContractTestCase` verifies the 4-layer strictly acyclic dependency DAG (`BIP051-D1`), `TypedModuleSummary` export parity across target overlays (`BIP051-D4`), `babble.path` (`-I`) overrides and `--no-std-override`, `babblec` AOT jar/Wasm bundling, and zero-import `wasm-bare` compilation for Layers 0–1.
   - `StdPortableParityTestCase` executes every `src/test/batest/std/*.batest.md` spec on the JVM with `forcePortable=true`, guaranteeing 100% parity between portable pure-Babble fallbacks and `*.jvm.ba` overlays (`BIP051-D18`).
3. **Layer 3 — Host Capability & AOT Harnesses (`StdHostCapabilitiesTestCase`, `ModuleSourcesTestCase`, `BabblecTestCase`, `MainTestCase`):**
   - `@TempDir` real filesystem I/O, `std/sys` (`env`, `args`, `process`, `secureRandomBytes`), `std/time` (`clock`), loopback TCP/UDP/HTTP on JVM, Node.js `wasm-js` real `node:fs` + `worker_threads` sync `fetch()` loopback HTTP, `std/ffi/jvm` / `std/ffi/js` / `std/ffi/c` (JDK 21 `UNSUPPORTED` stub), and compile-time target gating.
4. **Layer 4 — Java Differential Property & Stateful Fuzzing (`StdDifferentialPropertyTestCase`):**
   - Exhaustive ULP-bounded differential testing of pure-Babble `fdlibm` (`std/math`) against `java.lang.StrictMath` across specials and deterministic random sweeps (`BIP051-D16`).
   - Deterministic seeded randomized stateful differential fuzzing (4,900+ operations) of pure-Babble `ArrayList`, `LinkedHashSet`, `LinkedHashMap`, `TreeSet`, `TreeMap`, `Deque`, `PriorityQueue`, `BitSet`, and `LruCache` against `java.util.*` oracles.

Every phase closes with:
1. **Build, formatting & contract suites:**
- `mvn spotless:check && mvn -q package -DskipTests`
- `java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar -format -check examples babble-core/src/main/java/org/babblelang/axioms babble-core/src/main/resources/org/babblelang/std`
- `StdContractTestCase`, `StdPortableParityTestCase`, `StdHostCapabilitiesTestCase`, `StdDifferentialPropertyTestCase`, `ParserGrammarTestCase`, `FormatterTestCase`, `RuntimeBoundaryTestCase`, `ArchitectureBoundaryTestCase`, `AxiomsTestCase`, `ExamplesTestCase`.
2. **Coverage hill-climbing & preemptive adversarial soundness (`BIP032`, `BIP041`):** `-crib` coverage probes (`probe=Class:line` / `probe=babble.std.<mod>.ba:line`) + full `-Pbatest` 7-scope `>= 80%` / `>= 90%` combined gate (`./src/tools/ci_gate.sh --argon`).
3. **End-to-end acceptance:** Byte-identical `examples/raytracer/assets/scene.ppm` (with both `core/math.ba` and `core/rng.ba` migrated to `std/math` and `std/sys.Lcg32`) across JVM and `babblec -target wasm-js` under Node.js.

---

## 11. Bibliography

- **`[RLM21]`** Alex Reinking, Ningning Xie, Leonardo de Moura, and Daan Leijen. *"[Perceus: Garbage Free Reference Counting with Reuse](https://doi.org/10.1145/3453483.3454032)."* In **Proceedings of the 42nd ACM SIGPLAN International Conference on Programming Language Design and Implementation (PLDI '21)**, pp. 96–111, June 2021. DOI: [`10.1145/3453483.3454032`](https://doi.org/10.1145/3453483.3454032).
  - **Contribution to `BIP051`:** Supplies the Perceus reference-counting + FBIP reuse execution model informing `BIP051-D2` (combining `unique` zero-RC deterministic drops/reuse with acyclic RC and cycle-GC fallback on future native/linear-memory targets).
- **`[RustStd]`** The Rust Project Developers. *"[The Rust Standard Library (`core`, `alloc`, `std`)](https://doc.rust-lang.org/std/)."*
  - **Contribution to `BIP051`:** Establishes the tiered no-OS → collections → hosted-OS separation that underpins `BIP051-D1`'s 4-layer acyclic DAG.
- **`[ZigStd]`** Zig Software Foundation. *"[Zig Standard Library (`std.mem.Allocator`, `std.Io`, `std.posix`)](https://ziglang.org/documentation/master/std/)."*
  - **Contribution to `BIP051`:** Inspires decoupling I/O execution models behind capability interfaces without coloring caller signatures (`BIP051-D7`, `BIP051-D9`) and cleanly factoring `Allocator` as an explicit SPI (`BIP051-D2`).
- **`[KMP]`** JetBrains. *"[Kotlin Multiplatform — Expected and Actual Declarations & `kotlin-stdlib`](https://kotlinlang.org/docs/multiplatform-expect-actual.html)."*
  - **Contribution to `BIP051`:** Demonstrates multi-target JVM + WasmGC + Native stdlib architecture combining zero-wrapper `java.util.*` JVM identity with single-source portable implementations (`BIP051-D4`, `BIP051-D10`).
- **`[JEP444]`** Ron Pressler. *"[JEP 444: Virtual Threads](https://openjdk.org/jeps/444)."* OpenJDK, JDK 21 (September 2023).
  - **Contribution to `BIP051`:** Enables high-concurrency synchronous-looking `std/io` and `std/net` APIs on the JVM without `async`/`await` coloring (`BIP051-D9`).
- **`[JEP454]`** Maurizio Cimadamore. *"[JEP 454: Foreign Function & Memory API](https://openjdk.org/jeps/454)."* OpenJDK, JDK 22 (March 2024).
  - **Contribution to `BIP051`:** Supplies the JVM backend for `std/ffi/c` and confined `Arena` memory scopes, strengthened statically by Babble's `borrowed` escape checking (`BIP051-D12`).
- **`[GoStd]`** The Go Authors. *"[Go Standard Library (`io`, `io/fs`, `net`, `iter`)](https://pkg.go.dev/std)."*
  - **Contribution to `BIP051`:** Demonstrates tiny orthogonal I/O interfaces (`Reader`, `Writer`, `Fs`) and synchronous-looking concurrency (`BIP051-D7`, `BIP051-D9`).
- **`[WASM30]`** W3C WebAssembly Working Group. *"[WebAssembly Core Specification, Release 3.0](https://www.w3.org/TR/wasm-core-3/)."* September 2025.
  - **Contribution to `BIP051`:** Baseline target for WasmGC overlays (`wasm-js`, `wasm-bare`) and pure-Babble `std/collections` lowering.
- **`[JSPI]`** WebAssembly Community Group. *"[JavaScript Promise Integration (JSPI) for WebAssembly](https://github.com/WebAssembly/js-promise-integration)."* 2025–2026.
  - **Contribution to `BIP051`:** Allows synchronous-looking `std/net.HttpClient` calls to bridge browser `fetch()` promises without forcing `async` coloring into Babble (`BIP051-D9`).
- **`[CLS07]`** Duncan Coutts, Roman Leshchinskiy, and Don Stewart. *"[Stream Fusion: From Lists to Streams to Nothing at All](https://doi.org/10.1145/1291151.1291199)."* ICFP '07, pp. 315–326, 2007.
  - **Contribution to `BIP051`:** Motivates lifting `std/func` `Seq` pipelines directly into `BIP042`'s `PIPE_*` E-graph fusion dialect (`BIP051-D11`).
