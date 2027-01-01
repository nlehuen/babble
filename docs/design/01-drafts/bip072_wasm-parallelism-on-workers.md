# BIP072: Real Parallelism on WebAssembly with a Worker Pool

|                   |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   |
|-------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**           | 072                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                               |
| **Date**          | 2026-12-19                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                        |
| **Status**        | Draft (`BIP072-D1`–`BIP072-D9` proposed; `BIP072-Q1` settled by `BIP089-D9`; `BIP072-Q2`–`BIP072-Q8` open; `BIP072-P1`–`BIP072-P3` planned)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                       |
| **Depends on**    | verified structured parallelism ([bip043_parallelism.md](../04-implemented/bip043_parallelism.md): `Send`/`Sync`, `threadsafe`, `BIP043-D6`, `BIP043-D8`, `BIP043-D9`), the WebAssembly 3.0 backend ([bip025_compile-to-wasm.md](../04-implemented/bip025_compile-to-wasm.md): `wasm-js` glue, closed-world linking, `BIP025` §10), capabilities and `freeze` ([bip053_unified-capabilities-alias-heap-and-typed-tree.md](../04-implemented/bip053_unified-capabilities-alias-heap-and-typed-tree.md)), target overlays ([bip051_standard-library.md](../04-implemented/bip051_standard-library.md)), the eleven-engine matrix ([bip067_eleven-engine-batest-matrix.md](../04-implemented/bip067_eleven-engine-batest-matrix.md)) |
| **Scope**         | Running `std/parallel` combinators, then `parallel (...)` branches, on several threads in `-target wasm-js` programs, using a pool of Web Workers (browser) or `worker_threads` (Node.js) that each instantiate the same module, with captures and results copied between instances. The front end, the language and `std/parallel`'s signatures do not change. `-target wasm-bare` stays sequential. Shared-everything threads are the long-term target (`BIP072-P3`).                                                                                                                                                                                                                                                           |
| **Compatibility** | No language or `std` signature change. Every program keeps its meaning: pure constructs return exactly what sequential execution returns (`BIP043-D6`), and `io threadsafe` callbacks keep `BIP043-D9`'s unordered semantics. Any fork the runtime cannot offload runs sequentially, as today.                                                                                                                                                                                                                                                                                                                                                                                                                                    |

---

## 1. Summary

`BIP043` verifies `parallel (...)` and `std/parallel` on every target, but on WebAssembly it lowers them sequentially (`BIP043-D8`, `WasmControlAndTypeEmitter.emitParallel`, and the portable `std/parallel.ba`). The reason given there, and in `BIP025` §10, is that real threads would need WasmGC objects shared between threads, which only the shared-everything threads proposal offers.

That proposal is still at Phase 1, and the threads that browsers and Node.js ship today (`SharedArrayBuffer`, `Atomics` and workers) share **linear memory** only. Babble's Wasm backend has no linear memory: every value, strings included, is a WasmGC struct or array, and a GC reference can neither be shared with a worker nor posted to one.

This BIP observes that `BIP043`'s static guarantees make sharing unnecessary. On WebAssembly there are no synchronized Java types, so every `Sync` value a parallel task can capture is deeply immutable, and every `Send` value it receives by `move(...)` has no other owner. Copying such a value into another instance is therefore invisible to the program, apart from reference identity, which `BIP072-D5` preserves. The BIP proposes to:

1. run offloaded tasks on a pool of workers that each instantiate the same compiled module, without running its top-level code (`BIP072-D1`);
2. copy captures and results with serializers that the closed-world linker generates per type (`BIP072-D2`, `BIP072-D3`);
3. install in each worker the immutable module globals the task can reach (`BIP072-D4`);
4. map objects a worker received back to the caller's originals when they come back in a result (`BIP072-D5`);
5. block the caller with `Atomics.wait` where the platform allows it, and fall back to sequential execution elsewhere (`BIP072-D6`);
6. share `std/parallel`'s chunk-claiming protocol, cancellation and exception rule with the JVM's `ParallelSupport` (`BIP072-D7`);
7. decide at compile time which call sites can be offloaded (`BIP072-D8`), and keep `-target wasm-bare` sequential (`BIP072-D9`).

The first phase (`BIP072-P1`) covers `std/parallel` over ranges and primitive arrays, enough for `examples/raytracer` to render rows in parallel in WebAssembly as it already does on the JVM.

## 2. Motivation

### 2.1 What Happens Today

```babble
# examples/raytracer/io/jvm/png.ba (JVM): rows rendered on PlatformRuntime's ForkJoinPool
def pixels = array of int (cam.imageHeight, cam.imageWidth)
par.forEachSliceMut(pixels, fn (j, row: mut slice of int) -> (cam.renderRowRgb(j, scene.world, seed, row)), threads: threads)
```

The same call compiles for WebAssembly and runs one row after another. `raytracer_wasm.ba` therefore renders through `sink.renderSequential`, and the browser canvas and playground use one core, even on a machine with eight. `cam` and `scene.world` are deeply immutable, so `BIP043` already accepts the closure as `threadsafe`. Only the backend stands in the way.

### 2.2 What the Platform Offers

|                           Mechanism                           |                  Shares                   |                                Status (December 2026)                                 |                    Usable by Babble's WasmGC heap                     |
|---------------------------------------------------------------|-------------------------------------------|---------------------------------------------------------------------------------------|-----------------------------------------------------------------------|
| Threads proposal: `SharedArrayBuffer`, `Atomics`, workers     | Linear memory, `i32`/`i64` atomics        | Standard. Browsers require cross-origin isolation (COOP/COEP) for `SharedArrayBuffer` | Not for objects; yes for counters, flags and transfer buffers         |
| Shared-everything threads (`shared` GC types, `thread.spawn`) | GC structs, arrays, globals, tables       | Phase 1. Behind a flag in V8                                                          | Yes, once stable: `Sync` maps onto `shared` types                     |
| `postMessage` / structured clone                              | Copies of JS values, `WebAssembly.Module` | Standard                                                                              | Not for GC objects (opaque to structured clone); yes for byte buffers |
| JS Promise Integration (JSPI)                                 | Suspends Wasm on a promise                | Shipping in Chrome; Firefox intends to ship                                           | Lets a main thread wait without `Atomics.wait`                        |

### 2.3 Why Copying Is Sound

A task (a chunk of a `std/parallel` combinator, or a `parallel (...)` branch) sees three kinds of values:

- **Captures that are `Sync`.** On the JVM a `Sync` value may be a synchronized Java object such as `AtomicInteger` (`BIP043` §2.4). On WebAssembly no such type exists: `BIP025` does not emulate `java.util.concurrent`, and no `axiom wasm.*` import is `sync`. A `Sync` value is therefore `const` and `Send` all the way down (`BIP043-D11`), so a copy cannot be told apart from the original by any read.
- **Values moved into a branch or borrowed `unique` for the construct** (`BIP043` §5, `BIP043-D7`). The caller cannot touch them until the join, so the task may work on a copy as long as the copy's final state comes back (`BIP072-P2`).
- **Results.** They are `Send`, fresh or moved, and the caller sees them only after the join.

The one observable difference is reference identity: class instances and arrays compare and hash by identity (`BIP025-I3`). `BIP072-D5` keeps identities within a task and across the round trip.

## 3. Goals and Non-Goals

**Goals**

- Offloaded `std/parallel` calls, and later `parallel (...)` expressions, use several cores in `-target wasm-js` programs on Node.js 24 and in browsers that allow it.
- On every non-throwing run, pure constructs return what sequential execution returns, on every thread count (`BIP043-D6`). The eleven `BIP067` engines stay green.
- No change to the front end, the language, or `std/parallel`'s signatures. Every check stays in `BIP043`.
- Programs that never use `parallel` get no slower and no larger.
- `examples/raytracer` renders `scene.ppm` byte-identically with workers, and measurably faster.

**Non-goals**

- Shared memory for Babble objects before shared-everything threads stabilize.
- Threads for `-target wasm-bare`, which has no host glue to start workers.
- Fine-grained task parallelism with sub-microsecond overhead. A fork costs a message round trip, so small forks stay inline (`BIP072-D6`).
- Emulating `java.util.concurrent` on WebAssembly.

## 4. Design

### 4.1 `BIP072-D1` (proposed): A Pool of Instances of the Same Module

`WasmJsGlueGen`'s `app.mjs` starts a worker pool the first time an offloadable call runs. Each worker receives the already compiled `WebAssembly.Module` (structured-cloneable, so it is not compiled again) and instantiates it with the same imports, in **worker mode**: the start function and `main` do not run, so top-level `println` and initialization side effects happen once, in the caller. Workers then wait for tasks.

The pool defaults to `cpu_count() - 1` workers (the caller works too), and honors `std/parallel`'s `threads:` argument as an upper bound. On Node.js the workers are `worker_threads`; in a browser they are module `Worker`s loading `app.mjs` itself.

### 4.2 `BIP072-D2` (proposed): Generated Serializers for `Send` and `Sync` Types

The linker already sees every type in the program (`WasmTypeSystem`, `BIP025`). For each type that can cross a task boundary, it generates a pair of functions that write a value to, and read it from, a byte buffer: scalars, `$String`, typed primitive arrays, `$RefArray`, records, classes, `enum` constants (by ordinal), tuples, ranges, frozen `$List`/`$Set`/`$Map` (keeping each key's stored hash, `BIP025-I3`), and closures.

Since every instance runs the same module, a closure crosses as the index of its code in a table of closure entry points plus its serialized environment, and an `enum` constant or a class's vtable is rebuilt locally from its id. Serialization preserves sharing and cycles inside one message with an identity table, so two captures that alias arrive aliased.

### 4.3 `BIP072-D3` (proposed): A Linear-Memory Transfer Buffer

Serializers write into an opt-in shared linear memory (`$mem_shared`, `memory 1`, backed by `SharedArrayBuffer`) provided by [BIP089](../04-implemented/bip089_wasm-hybrid-linear-memory-and-simd.md) (`BIP089-D2`, `BIP089-D9`, `BIP089-I6`), which the linker adds only to modules with an offloadable call site so programs that never use `parallel` keep `BIP025-D8`'s zero linear memory. The glue shares `$mem_shared` across workers for `Atomics` counters, transfer rings, and zero-copy read-only numeric slabs (frozen tensors and primitive arrays), falling back to `postMessage` buffer transfer where `SharedArrayBuffer` is unavailable. The alternative, GC byte arrays read by exported accessors, avoids the memory but costs one call per element (`BIP072-Q1`, settled by `BIP089-D9`).

### 4.4 `BIP072-D4` (proposed): Installing Module Globals in Workers

Compiled code reads module `def`s with `global.get`, not through a closure's environment, and a worker's globals start uninitialized because its top-level code never runs. `threadsafe` code cannot reach a module `var` (`BIP043`), so the globals a task can read are immutable `def`s. The linker computes, for each offloadable entry point, the immutable globals reachable through its call graph (every implementer for an interface call), and the glue sends them once per worker. Immutable globals never change after initialization, so a worker keeps them for later tasks. A fork during module initialization, while one of those globals is still unset, runs sequentially (`BIP072-Q3`).

### 4.5 `BIP072-D5` (proposed): Identity Round Trips

The caller numbers the objects with identity (class instances and arrays) that it sends. A worker records that numbering when it reads them, and when one of them appears in a result, it writes a back reference instead of a copy. The caller then hands back its original object, so `a == b` and identity-hashed set and map lookups give the same answers as in sequential execution. Fresh objects allocated by the task are new in either execution, so they need no mapping.

### 4.6 `BIP072-D6` (proposed): Blocking, and When to Stay Sequential

The calling Wasm code expects the call to return its result, so the caller must wait for the workers. Where `Atomics.wait` is allowed (Node.js on any thread, and browser workers, such as the playground's `playground-worker.js`, in a cross-origin isolated page), the glue waits on a `SharedArrayBuffer` word, as it already does for synchronous `fetch`. On a browser main thread, waiting needs JSPI (`BIP072-Q2`). Without either, the call runs sequentially.

A call also runs sequentially when there is no idle worker, when it runs inside a worker (a nested fork, until work stealing is considered, `BIP072-Q6`), or when its range has fewer elements than its chunk size. Sequential fallback is always correct, because it is what every Wasm program does today.

### 4.7 `BIP072-D7` (proposed): One Chunk Protocol on Both Backends

Workers claim chunks with `Atomics.add` on a shared counter and skip unclaimed chunks once a cancellation word is set, which is the protocol `formal/BabbleFormal/ParallelProtocol.lean` already models for `ParallelSupport`. Chunk sizes use the same adaptive policy as the JVM. As in `PlatformRuntime.forkJoin`, the first failure observed is rethrown in the caller, with the other failures attached as suppressed exceptions: a worker serializes a `$BabbleException`'s kind, message, cause and stack text, and the caller rebuilds it. `reduce` keeps its partition-tree shape (`BIP043-D14`), so `associative` combiners give sequential results. Host calls from `io threadsafe` callbacks (`forEach` printing, `BIP043-D9`) are forwarded to the caller's `STDOUT`/`STDERR`, in no particular order, as on the JVM.

### 4.8 `BIP072-D8` (proposed): Compile-Time Eligibility

A `std/parallel.wasm-js.ba` overlay (`BIP051` target overlays) routes each combinator through a linker intrinsic. The linker offloads a call site only when it can generate serializers for every capture, every reachable global and the result type; any other call site keeps the sequential body, chosen at compile time. In `BIP072-P1`, eligible sites take a range or an `int`/`long`/`double` array and produce scalars, strings or primitive arrays (frozen or fresh) per element. `wat` goldens show which branch a site took.

### 4.9 `BIP072-D9` (proposed): `wasm-bare` Stays Sequential

`-target wasm-bare` has no glue to start workers and must stay importable anywhere, so it keeps `BIP043-D8`'s sequential lowering. The overlay applies to `-target wasm-js` only.

## 5. Costs and Risks

|                  Cost                   |                                                                 Mitigation                                                                 |
|-----------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------|
| Serializer code size                    | Generated only for types that reach an offloadable site, in modules that have one                                                          |
| Copying a large scene into every worker | Captures go once per worker per call. A later refinement may cache immutable captures across calls by identity (`BIP072-Q4`)               |
| Worker start-up (instantiation)         | Lazy, on the first offloadable call, with the compiled `Module` shared. Short programs that never reach the threshold never start a worker |
| Browser isolation (COOP/COEP)           | Without isolation, browser runs stay sequential (`BIP072-D6`). The playground's hosting decides whether it can be isolated (`BIP072-Q2`)   |
| Two execution paths to test             | A glue option forces offloading with one-element chunks, and the Wasm engines run under it in CI (`BIP072-Q7`)                             |

## 6. Shared-Everything Threads (`BIP072-P3`)

Once shared-everything threads ship in Node.js and in stable browsers, the linker can declare `Sync` types as `shared` GC types and spawn threads that read them in place. The serializers, the back references and the global installation then go away, and fine-grained `parallel (...)` becomes affordable. The front end needs no change for that either: `BIP043`'s `Send`/`Sync` split is already the distinction the proposal draws between shared and unshared types. The worker pool, the chunk protocol and the compile-time eligibility of `BIP072-P1` stay as they are.

## 7. Open Questions

- **`BIP072-Q1` (settled by `BIP089-D2` / `BIP089-D9`):** Transfer buffer uses `BIP089`'s opt-in `$mem_shared` (`SharedArrayBuffer`) linear memory added only to modules with offloadable parallel call sites, preserving `BIP025-D8`'s zero linear memory for pure-GC modules.
- **`BIP072-Q2`:** Browsers: should the playground and `wasm_canvas.html` be served cross-origin isolated (headers, or a service worker that adds them), and should a browser main thread wait with JSPI instead of falling back?
- **`BIP072-Q3`:** Globals: compute the reachable set per entry point (`BIP072-D4`), or send every initialized immutable global once per worker, which is simpler but larger?
- **`BIP072-Q4`:** Should records be deduplicated in a message, and should immutable captures be cached in workers across calls?
- **`BIP072-Q5`:** Pool size and start-up: lazy and `cpu_count() - 1` by default (`BIP072-D1`), or a glue option set by the host page?
- **`BIP072-Q6`:** Nested forks inside workers: always inline, or a work-stealing deque shared through `Atomics`?
- **`BIP072-Q7`:** Testing: a twelfth engine (`compiler-wasm-o2-workers`), or a forced-offload flag on the existing Wasm engines?
- **`BIP072-Q8`:** `forEach` output: forward host calls unordered (`BIP043-D9`), or buffer per chunk and flush in chunk order for readability?

## 8. Phases

### `BIP072-P1` (planned): `std/parallel` over Ranges and Primitive Arrays

Worker pool and worker mode (`BIP072-D1`), serializers for the `Sync` captures and primitive results these combinators need (`BIP072-D2`, `BIP072-D3`), global installation (`BIP072-D4`), blocking and fallback (`BIP072-D6`), the shared chunk protocol, cancellation and exceptions (`BIP072-D7`), and the `std/parallel.wasm-js.ba` overlay with compile-time eligibility (`BIP072-D8`) for `map`, `mapLong`, `filter`, `reduce`, `fill` and `forEach` over ranges and `int`/`long`/`double` arrays. `examples/raytracer/raytracer_wasm.ba` renders rows with `std/parallel.map`, as `io/jvm/png.ba` does.

### `BIP072-P2` (planned): `parallel (...)` and the Remaining Combinators

Identity round trips (`BIP072-D5`), arbitrary `Send` results, combinators over `list` and reference arrays, `mapInPlace` and `forEachMut` with their chunks copied back, and `parallel (...)` branches, lowered by `WasmControlAndTypeEmitter` to one task per branch with the caller running the first. With `BIP070`, `babblebabble`'s guest `parallel` then also uses workers in the Wasm playground.

### `BIP072-P3` (tentative): Shared-Everything Threads

Replace copying with `shared` GC types once the proposal is stable on Node.js and in browsers (§6).

## 9. Verification and Exit Criteria

- Every `.batest.md` case passes on the Wasm engines with offloading forced (one-element chunks, four workers), and gives the same outcome as without it.
- New specs pin the fallbacks (no isolation, nested fork, fork during module initialization), exceptions from several chunks, identity round trips (`BIP072-P2`), and unordered `forEach` output.
- `BIP032` rounds probe aliasing across the boundary: a capture mutated after the join, a moved value used after the join, and identity comparisons between results and captures.
- `examples/raytracer` renders a byte-identical `scene.ppm` with workers, and at least twice as fast with four workers on Node.js 24.
- Programs without an offloadable call site produce identical `.wasm` bytes.

## 10. Relationship to Other BIPs

- **`BIP043`:** amends `BIP043-D8` (sequential Wasm lowering becomes the fallback for `wasm-js`) and reuses its static guarantees unchanged.
- **`BIP025`:** amends §10 (no Wasm threads in initial phases) and `BIP025-D8` (a transfer memory in modules that offload, pending `BIP072-Q1`).
- **`BIP070`:** independent. `BIP070` makes `babblebabble` evaluate guest branches with host `parallel (...)`; `BIP072-P2` makes host `parallel (...)` use workers on WebAssembly, so together they bring real threads to the playground.
- **`BIP089`:** [BIP089](../04-implemented/bip089_wasm-hybrid-linear-memory-and-simd.md) owns the opt-in multi-memory (`$mem_local` / `$mem_shared`) and `Atomics` (`0xFE`) substrate (`BIP089-D2`, `BIP089-D9`, `BIP089-I6`), settling `BIP072-Q1` and enabling workers to share frozen numeric slabs in place alongside `BIP072`'s transfer ring.
- **`BIP046`:** `ParallelProtocol.lean` models the chunk protocol both backends share (`BIP072-D7`).
