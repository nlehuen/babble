# BIP043: Verified Structured Parallelism (`Send`, `Sync`, `threadsafe`, `parallel`, and `std/parallel`)

|                |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                       |
|----------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**        | 043                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   |
| **Date**       | 2026-11-28 *(refreshed 2026-12-20 to reflect `BIP053`, `BIP056`, `BIP059`, `BIP069`, and `BIP070-I1`)*                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                |
| **Status**     | Implemented (`BIP043-D1`–`D15` settled; `BIP043-I1`–`I6` implemented in `RM042`; DRF, `ModalKindTable`, and runtime protocols verified in Lean 4 via `BIP046-I4`)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                     |
| **Depends on** | Core types & collections ([bip011_core-types.md](bip011_core-types.md)), higher-order function effects ([bip017_higher-order-function-effects.md](bip017_higher-order-function-effects.md)), `PlatformRuntime` / `ScopedValue` / `StructuredTaskScope` editions ([bip018_tracking-java-improvements.md](../03-in-progress/bip018_tracking-java-improvements.md) `BIP018-P2`–`P3`), curated & bytecode-inferred axioms ([bip019_refactoring-axioms.md](bip019_refactoring-axioms.md), [bip030_axiom-nullability-and-inferred-effects.md](bip030_axiom-nullability-and-inferred-effects.md)), `array of T` ([bip020_array-types.md](bip020_array-types.md)), optional/named arguments & generic functions ([bip021_optional-variadic-overloaded-arguments.md](bip021_optional-variadic-overloaded-arguments.md)), intersection types ([bip022_intersection-types.md](bip022_intersection-types.md)), WebAssembly 3.0 backend ([bip025_compile-to-wasm.md](bip025_compile-to-wasm.md)), exception handling ([bip028_exception-handling.md](bip028_exception-handling.md)), ranges ([bip031_ranges.md](bip031_ranges.md)), immutable `def` / mutable `var` ([bip034_immutable-def-and-mutable-var.md](bip034_immutable-def-and-mutable-var.md)), `init` constructors ([bip040_constructors.md](bip040_constructors.md)), E-graph pipeline rewrites ([bip042_egraph-pipeline-rewrites.md](bip042_egraph-pipeline-rewrites.md)), standard library `std/...` & `babble.path` ([bip051_standard-library.md](bip051_standard-library.md)), unified `CallContract` effect checker ([bip052_unified-call-contract-and-effect-checker.md](bip052_unified-call-contract-and-effect-checker.md)), 2×3 reference capabilities & `AliasHeap` ([bip053_unified-capabilities-alias-heap-and-typed-tree.md](bip053_unified-capabilities-alias-heap-and-typed-tree.md)), multi-module Maven reactor ([bip055_multi-module-maven-and-babble-plugin.md](bip055_multi-module-maven-and-babble-plugin.md)), `enum` ([bip056_enums.md](bip056_enums.md)), `tuple` ([bip059_tuples-and-variadic-type-packs.md](bip059_tuples-and-variadic-type-packs.md)), and surface grammar ([bip069_grammar-consistency-and-readability.md](bip069_grammar-consistency-and-readability.md)) |
| **Scope**      | Statically verified, data-race-free structured data and task parallelism across Babble's thread-safe `Interpreter`, JVM bytecode compiler (`PlatformRuntime` + `ParallelSupport` on JDK 21 `ForkJoinPool` → JDK 28+ `StructuredTaskScope`), and WebAssembly 3.0 backend: two auto-derived, erased TitleCase marker interfaces (`Send` and `Sync`), pure-by-default `threadsafe` function effect inference with explicit opt-in on `io`/`volatile`/`mut`/Java `axiom`s, scoped read-only borrowing and disjoint in-place parallel mutation on `mut unique` collections, a minimal `parallel (...) [then (...)]` fork-join expression, and `std/parallel` data-parallel combinators (`map`, `mapLong`, `filter`, `reduce`, `forEach`, `fill`, `mapInPlace`, `forEachMut`)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                               |

---

## 1. Summary & Vision

Babble's static effect and capability system ([bip052_unified-call-contract-and-effect-checker.md](bip052_unified-call-contract-and-effect-checker.md), [bip053_unified-capabilities-alias-heap-and-typed-tree.md](bip053_unified-capabilities-alias-heap-and-typed-tree.md), [bip017_higher-order-function-effects.md](bip017_higher-order-function-effects.md)) already gives the compiler deep knowledge of **purity** (`@HERMETIC`), **determinism** (`@DETERMINISTIC`), **2×3 reference capabilities** (`{const, mut} × {unique, borrowed, shared}` with `AliasHeap`-verified `freeze` and `isDeeplyUnique`), and **algebraic laws** (`associative`, `commutative`, `idempotent`).

**BIP043** builds **verified structured data and task parallelism** directly onto those three existing static hierarchies without adding a fourth hierarchy or a single new reference-capability keyword (see [bip044_babble-hierarchies.md §7](../05-reference/bip044_babble-hierarchies.md#7-how-bip043-parallelism-extends-the-three-hierarchies)). Its Data-Race Freedom (DRF), `ModalKindTable` `Send`/`Sync` derivation, `const` + `Send` → `Sync` soundness, left-seed partition-tree `reduce` equivalence, and runtime chunking/cancellation protocols are mechanically verified in Lean 4 under [`formal/BabbleFormal/`](../../../formal/README.md) (`BIP046-I4`, zero `sorry`, zero custom axioms):

1. **Two auto-derived structural marker interfaces (`Send` and `Sync`, `BIP043-D2`, `BIP043-D10`, `BIP043-D11`):**
   Purely static, erased TitleCase built-in interfaces inspired by Rust's `Send`/`Sync` auto-traits, composing with Babble's `T: Bound`, `interface extends`, `BIP022` intersection types (`Hittable & Sync`), `BIP053` `const` capabilities (`const shared` / `const unique` of any `Send` type is `Sync`), and `axiom ...: class notnull send sync (...)`. Pure Babble types derive `Send` and `Sync` automatically from their fields and methods via `ModalKindTable`; Java host classes default conservatively to `!Send, !Sync` until axiomatized (or declared `immutable`).
2. **Pure-by-default `threadsafe` effect inference (`BIP043-D3`, `BIP043-D12`):**
   Pure-by-default Babble functions (`fn (...)`) are automatically inferred `@THREADSAFE` whenever their captures are `Sync` (including `const shared` `Send` values, or disjoint moved `mut unique` `Send` values inside `parallel (...)`) and every callee is `threadsafe` (or a hermetic `mut` call on an exclusively locally owned target). Pure methods on interfaces extending `Send` or `Sync` default to `@THREADSAFE` (`BIP043-D12`). Only `io`, `volatile`, `mut`, and Java `axiom` methods opt in explicitly with `threadsafe` (e.g., `def incrementAndGet: fn mut nothrow threadsafe (): int` inside `axiom java.util.concurrent.atomic.AtomicInteger`).
3. **Minimal fork-join syntax + `std/parallel` combinators (`BIP043-D4`, `BIP043-D5`):**
   - Static K-way fork-join uses a single pure-`SLL` expression: **`parallel (def a = e1; def b = e2) [then (...)]`** — binding named branch results directly and supporting zero-ceremony `move(...)` of disjoint `mut unique` locals across sibling branches without needing one-shot (`FnOnce`) closures.
   - Dynamic N-way data parallelism lives in **`std/parallel`**: `map`, `mapLong`, `filter`, `reduce` (requiring `associative`), `forEach` (`io threadsafe`), and disjoint in-place mutators (`fill`, `mapInPlace`, `forEachMut`).
   - Neither `parallel for` loop syntax nor dynamic `std/parallel.scope` task handles are included in v1 (both remain clean, additive extensions for later).
4. **Scoped read-only borrowing & disjoint in-place mutation (`BIP043-D7`, `BIP043-D13`):**
   A caller-owned `mut unique` collection (`list` / `array`) can be borrowed read-only (`const borrowed`) across a structured parallel call or `parallel (...)` expression without an irreversible `freeze(...)` — returning `mut unique` and mutable once the parallel construct joins — or updated in place across disjoint indices (`parallel.fill`, `parallel.mapInPlace`, and deeply unique `parallel.forEachMut`) with zero intermediate allocation.
5. **Fail-fast structured cancellation & cross-target portability (`BIP043-D6`, `BIP043-D8`, `BIP043-D9`):**
   All parallel constructs enforce structured lifetime bounds (every worker finishes before the construct exits) and fail-fast cancellation on exceptions, backed by adaptive dynamic chunking behind `PlatformRuntime` (`ForkJoinPool` on JDK 21, `StructuredTaskScope` on JDK 28+ per `BIP018-P3`), a thread-safe `Interpreter`, and deterministic sequential lowering on single-threaded WebAssembly 3.0 (`BIP025`) with identical compile-time safety checks everywhere.

### Non-Goals for `BIP043`

- **No raw locks, mutex primitives, condition variables, or `async`/`await`:** Babble's v1 concurrency story is structured CPU/data parallelism, not unstructured thread spawning or server-side async I/O.
- **No `parallel for` syntax:** `break`/`continue`/`return` have ambiguous parallel semantics, and `std/parallel` combinators align with `BIP042`'s `PIPE_*` E-graph fusion seam and `BIP021` named arguments (`threads:`, `chunkSize:`).
- **No dynamic `std/parallel.scope` / `Task of T` handles in v1:** Deferred until dynamic `while`-loop spawning or first-wins task racing proves necessary (`BIP043-D5`).
- **No multi-threaded WebAssembly runtime inside `BIP043`:** Wasm 3.0 enforces the full static contract and lowers deterministically to sequential execution (`BIP025` §12, `BIP043-D8`). Multi-core worker-pool execution on `-target wasm-js` is proposed in draft [bip072_wasm-parallelism-on-workers.md](../01-drafts/bip072_wasm-parallelism-on-workers.md), and real multi-threaded `parallel (...)` in `babblebabble` is in progress in [bip070_real-threads-in-babblebabble.md](../03-in-progress/bip070_real-threads-in-babblebabble.md).

---

## 2. Motivating Examples

### 2.1 Verified Parallel Rendering in `examples/raytracer`

Prior to `BIP043`, [`examples/raytracer/io/jvm/png.ba`](../../../examples/raytracer/io/jvm/png.ba) had to spawn raw `java.lang.Thread` instances, claim rows via `AtomicInteger`, mutate a shared `BufferedImage` inside `fn io`, and could not run multi-threaded in interpreted mode or port cleanly to WebAssembly.

With `BIP043`, [`examples/raytracer/core/interfaces.ba`](../../../examples/raytracer/core/interfaces.ba), [`examples/raytracer/core/scene.ba`](../../../examples/raytracer/core/scene.ba), and [`examples/raytracer/io/jvm/png.ba`](../../../examples/raytracer/io/jvm/png.ba) render scanlines in parallel with static data-race freedom across both compiled JVM bytecode and the thread-safe `Interpreter`, while compiling the same core seamlessly to WebAssembly 3.0:

```babble
def par = import("std/parallel")

# Core interface declares `Send` (enforced on all implementations).
# Pure methods on a `Send` interface default to `threadsafe` (BIP043-D12).
# Mutable builders like HittableList can implement Hittable, and storing `world`
# as a `def` field in `Scene` holds it as `const shared Hittable`, which is `Sync`!
export def Hittable = interface extends Describable, Send (
    def hit: fn (r: Ray, tmin: double, tmax: double): HitRecord?
    def boundingBox = fn (): AABB -> (AABB.empty)
    def kind = fn (): string -> ("hittable")
)

export def Scene = record (
    name: string,
    world: Hittable,
    camera: Camera,
    defaultSeed: int = 2026
)

# Portable, zero-race parallel scanline and flat-buffer rendering:
export def renderRows = fn (
    scene: Scene,
    threads: int = 0,
    seed: int = scene.defaultSeed
): mut unique list of array of int -> (
    def cam = scene.camera
    par.map(
        0..<cam.imageHeight,
        fn (j: int): shared array of int -> (
            def row = array of int (cam.imageWidth)
            cam.renderRowRgb(j, scene.world, seed, row.asSliceMut())
            freeze(row)
        ),
        threads: threads
    )
)

# Or fill a flat pixel buffer directly by index with zero row-list allocation:
export def renderFlat = fn (
    scene: Scene,
    threads: int = 0,
    seed: int = scene.defaultSeed
): mut unique array of int -> (
    def cam = scene.camera
    def width = cam.imageWidth
    def height = cam.imageHeight
    def pixels = array of int (width * height) # inferred `mut unique array of int`
    par.fill(pixels, fn (idx: int): int -> (
        cam.renderPixelPacked(idx % width, idx // width, scene.world, seed)
    ), threads: threads)
    move(pixels)
)
```

### 2.2 Heterogeneous Divide-and-Conquer with `unique` Moves (`parallel (...)`)

Divide-and-conquer tasks move disjoint `mut unique` locals directly into sibling branches and receive `mut unique` branch results in `then (...)` without needing one-shot `FnOnce` closures:

```babble
def buildPair = fn (
    leftItems: mut unique list of Hittable,
    rightItems: mut unique list of Hittable
): mut unique BVHNode -> (
    parallel (
        def left = buildBvh(move(leftItems))
        def right = buildBvh(move(rightItems))
    ) then (
        BVHNode(freeze(left), freeze(right))
    )
)
```

- `leftItems` and `rightItems` are disjoint `mut unique` locals: `ParallelEffectAnalyzer` rejects moving or using the same local in two sibling branches (`Cannot move 'leftItems' in parallel while another branch also uses it`), while preserving `mut unique` (and freshness per `BIP070-I1`) on `left` and `right` inside `then (...)`.

### 2.3 Scoped Read-Only Borrowing, `associative` Reductions & In-Place Particle Updates

```babble
def par = import("std/parallel")

# 1. Scoped read-only borrow of a `mut unique` list (no irreversible `freeze`!)
def xs = list of double ()
xs.add(1.0); xs.add(2.0); xs.add(3.0)
def squares = par.map(xs, fn (x: double): double -> (x * x))
xs.add(4.0) # Still `mut unique` and mutable after `par.map` joins!

# 2. Verified deterministic tree reduction (`associative` required on combiner;
#    left-seed `combine(seed, treeFold(xs))` needs no monoid identity per BIP043-D14)
def total: long = par.reduce(
    0..<1000000,
    0L,
    fn (i: int): long -> (long(i) * long(i)),
    fn associative commutative (a: long, b: long): long -> (a + b)
)

# 3. Disjoint in-place mutation of a deeply unique collection (`AliasHeap.isDeeplyUnique`, BIP043-D13)
def particles = buildUniqueParticles(10000) # `mut unique list of mut Particle`
def updated = par.forEachMut(
    move(particles),
    fn threadsafe (p: mut Particle): void -> (
        p.integrate(dt)
    )
)
```

### 2.4 Synchronized Shared Java Interop (`AtomicInteger`, `ConcurrentHashMap`)

```babble
# Excerpt from babble-core/src/main/java/org/babblelang/axioms/java/util/concurrent/atomic/curated.ba:
axiom java.util.concurrent.atomic.AtomicInteger: class notnull send sync (
    def incrementAndGet: fn mut nothrow threadsafe (): int
    def get: fn volatile nothrow threadsafe (): int
) static (
    def new: fn nothrow fresh (initialValue: int)
)

def par = import("std/parallel")
def hits = java.util.concurrent.atomic.AtomicInteger(0)
par.forEach(0..<1000, fn io threadsafe (i: int): void -> (
    if testHit(i) then (discard(hits.incrementAndGet()))
))
```

---

## 3. Type-System Foundation: `Send` and `Sync` Marker Interfaces

### 3.1 Why Two Separate Structural Traits (`BIP043-D2`, `BIP043-D10`, `BIP043-D11`)

Babble's 2×3 reference capability grid (`{const, mut} × {unique, borrowed, shared}`, `BIP053`) tracks **aliasing, mutability, and escape**, not **thread affinity** or **synchronized interior mutability**:

|                                          Concept                                           |                               Example                               | Alias-isolated (`unique`)? | Safe to move across threads (`Send`)? |    Safe to share across threads (`Sync`)?    |
|--------------------------------------------------------------------------------------------|---------------------------------------------------------------------|----------------------------|---------------------------------------|----------------------------------------------|
| Core scalars, `enum`, deep `record`, `const shared`/`const unique` `T` *(where `T: Send`)* | `int`, `Color`, `Vec3`, `const shared list of int` *(via `freeze`)* | Yes (or freely shared)     | **Yes**                               | **Yes**                                      |
| Pure Babble mutable `class`, `mut` `list`/`array`/`map` of `Send`                          | `Rng`, `mut list of int`, `mut array of double`                     | When `mut unique`          | **Yes**                               | **No** *(unsynchronized mutation)*           |
| Synchronized Java concurrent container / atomic                                            | `AtomicInteger`, `ConcurrentHashMap of (K, V)` *(K, V: Sync)*       | `mut shared`               | **Yes**                               | **Yes** *(synchronized interior mutability)* |
| Thread-affine Java host resource                                                           | `ThreadLocal of T`, `ReentrantLock` guard, UI handle                | Even when `unique`!        | **No**                                | **No**                                       |
| Un-axiomatized Java class or unconstrained `any`                                           | `java.awt.image.BufferedImage`, `any`                               | Conservative               | **No**                                | **No**                                       |

Separating **`Send`** (*safe to transfer ownership of a value to another thread*) from **`Sync`** (*safe to access a value concurrently from multiple threads through shared references*) captures all five rows cleanly:

```mermaid
flowchart LR
    subgraph Caps["Babble 2x3 Capabilities (BIP053)"]
        U["mut unique T"]
        C["const shared / const unique T"]
        S["mut shared T"]
    end

    subgraph Transfer["Thread-Safety Traits (BIP043)"]
        SEND["T: Send\n(safe to move across threads)"]
        SYNC["T: Sync\n(safe to share across threads)"]
    end

    U -->|"requires T: Send"| MOVE["Move into sibling task\n(parallel (...) / return value)"]
    U -->|"requires T: Send + threadsafe reads"| BORROW["Scoped const borrowed read\n(parallel.map(xs, ...) / parallel)"]
    U -->|"requires mut unique + T: Send"| INPLACE["Disjoint in-place mutation\n(parallel.fill / mapInPlace / forEachMut)"]
    C -->|"const + Send implies Sync*"| SHARE["Read-only cross-thread share\n(captures / inputs)"]
    S -->|"requires T: Sync"| CONC["Synchronized concurrent access\n(AtomicInteger / ConcurrentHashMap)"]

    SEND -.-> MOVE
    SYNC -.-> SHARE
    SYNC -.-> CONC
```

*\*For Java classes accessed through a `const` capability, invoking a method across threads still checks `@THREADSAFE` (§3.3), preventing hidden interior mutability such as `java.text.SimpleDateFormat.format`.*

### 3.2 Built-In Erased Marker Interfaces & Grammar Integration

- **`Send` and `Sync` are built-in, purely compile-time marker interfaces** pre-bound in the root type environment (`Resolver` / `TypeChecker`) — **zero new type-qualifier grammar rules** and **zero new reserved lowercase keywords** (so `channel.send(...)` and `def send = ...` continue to parse cleanly).
- They work everywhere an interface type is valid:
  - Generic bounds (`BIP021`, `BIP069`): `def f of (T: Sync, U: Send) = fn (...)`
  - Interface inheritance (`BIP002`): `def Hittable = interface extends Describable, Send (...)`
  - Intersection types (`BIP022`): `world: Hittable & Sync`, `payload: any & Send`
- **Purely static (erased at runtime):** Neither `Send` nor `Sync` has a JVM interface class or runtime tag (`RuntimeBoundaryTestCase` untouched). Runtime type tests `x is Send`, `x is Sync` (`Cannot test erased parallelism marker with 'is': Send`) and casts `x as Send`, `x as Sync` (`Cannot cast to erased parallelism marker: Send`) are **compile-time errors**. Narrowing `(any & Send)` with `x is Foo` preserves `Send` when `Foo` itself is `Send` (and narrows cleanly to `Foo & Send` for open interfaces).

### 3.3 Structural Auto-Derivation Rules (`ModalKindTable`)

A type `T` satisfies `Send` or `Sync` automatically according to its structure (with coinductive greatest-fixpoint cycle handling for recursive classes/records, proved sound in Lean 4 `BIP046-I4`), directly realized in Layer 1 by [`ModalKindTable.java`](../../../babble-core/src/main/java/org/babblelang/analysis/types/ModalKindTable.java)'s `Axis.PORTABILITY` (`Send`) and `Axis.CONTENTION` (`Sync`) mode-crossing axes (see [bip044_babble-hierarchies.md §7.2](../05-reference/bip044_babble-hierarchies.md#72-unifying-modalkindtableaxis-bip027-with-bip043-send--sync)):

|                                    Type `T`                                    |                                       `T <: Send` iff                                        |                                                                                   `T <: Sync` iff                                                                                    |
|--------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| Core scalars (`byte`..`string`, `null`, `nothing`), `enum` (`BIP056`)          | Always `true`                                                                                | Always `true`                                                                                                                                                                        |
| `range of E` (`BIP031`)                                                        | Always `true` *(discrete scalar / `enum` ranges; generic `Range` checks $E <: \text{Send}$)* | Always `true` *(generic `Range` checks $E <: \text{Sync}$, or `Send` if `const`)*                                                                                                    |
| `tuple of (T1, ..., Tn)` (`BIP059`, incl. spread pack `Args...`)               | $\forall i,\; T_i <: \text{Send}$                                                            | $\forall i,\; T_i <: \text{Sync}$                                                                                                                                                    |
| `record` with fields $f_1: T_1, \dots, f_n: T_n$                               | Non-capturing **and** $\forall i,\; T_i <: \text{Send}$                                      | Non-capturing **and** for each field $f_i$: $T_i <: \text{Sync}$ if `mut`, or $T_i <: \text{Send}$ if `def` (`const shared`, `BIP053` + `BIP043-D11`)                                |
| Babble `class` or `object` with `def`/`var` fields and methods                 | Non-capturing **and** $\forall i,\; T_i <: \text{Send}$                                      | Non-capturing, no `var` fields, no non-`threadsafe` `mut` methods, and each `def` field satisfies `Sync` (if `mut`) or `Send` (if `const shared`)                                    |
| Capability-qualified `const shared U` / `const unique U` (`isQualSync`)        | $U <: \text{Send}$                                                                           | $U <: \text{Send}$ *(`BIP043-D11`: guaranteed deeply immutable by `BIP053`; Java calls still require `@THREADSAFE`)*                                                                 |
| `array of E`, `list of E`, `set of E`, `sortedset of E`                        | $E <: \text{Send}$                                                                           | `false` as `mut` *(unsynchronized mutable container; `Sync` when `const shared`/`const unique` via `freeze(...)`, or scoped `const borrowed` of `mut unique`)*                       |
| `map of (K, V)`, `sortedmap of (K, V)`                                         | $K <: \text{Send} \land V <: \text{Send}$                                                    | `false` as `mut` *(same: `Sync` when `const shared`/`const unique` via `freeze(...)`, or scoped `const borrowed` of `mut unique`)*                                                   |
| `entry of (K, V)`                                                              | $K <: \text{Send} \land V <: \text{Send}$                                                    | $K, V <: \text{Sync}$ *(or `Send` for `const` type arguments)*                                                                                                                       |
| Union `A \| B` / Nullable `U?`                                                 | All members $<: \text{Send}$                                                                 | All members $<: \text{Sync}$                                                                                                                                                         |
| Intersection `A & B`                                                           | Any member $<: \text{Send}$                                                                  | Any member $<: \text{Sync}$                                                                                                                                                          |
| Open Babble `interface I`                                                      | `I` transitively `extends Send` (or `Sync`)                                                  | `I` transitively `extends Sync`                                                                                                                                                      |
| Generic type parameter `T: Bound`                                              | `Bound <: Send`                                                                              | `Bound <: Sync`                                                                                                                                                                      |
| `any` / `any?`                                                                 | `false` *(use `any & Send` / `any & Sync`)*                                                  | `false`                                                                                                                                                                              |
| Function type `fn ...` / `overload (...)`                                      | `@THREADSAFE` *(every alternative `@THREADSAFE` for `overload`)*                             | `@THREADSAFE` *(every alternative `@THREADSAFE` for `overload`)*                                                                                                                     |
| Type / module values (`ClassValue`, `JavaClassValue`, `JavaPackage`, `Module`) | Non-capturing *(always `true` for Java/module values)*                                       | Non-capturing *(always `true` for Java/module values)*                                                                                                                               |
| Java class `J of (A1, ..., Ak)`                                                | `immutable` or `axiom ...: class send` *(non-raw)* and $\forall i,\; A_i <: \text{Send}$     | `immutable` or `axiom ...: class sync` *(non-raw)* and each $A_i <: \text{Send}$ (if `const`) or $A_i <: \text{Sync}$ (if `mut`) *(`Send` and `Sync` are independent, `BIP043-D11`)* |

`null` is `Send` and `Sync`, so the markers read as `any?`: they convert to `any?` and not to `any`, while `any & Send` excludes `null`. Testing a `Send` with `!= null` (or `otherwise`) makes it an `any & Send` (`BIP032-I1`).

- **Interface implementation enforcement (`MemberTypes`):** If `interface Shared extends Sync` (resp. `Send`), any `class`, `record`, or `object` declaring `implements Shared` is statically verified against the table above; failure is a compile-time `TypeCheckException` naming the offending member (`Bad does not satisfy Sync: member 'n' is not Sync` or `Bad does not satisfy Send: field 'tls' is not Send`).
- **Curated axioms (`babble-core/src/main/java/org/babblelang/axioms/java/`):** Existing `Babble.g4` `axiom` syntax (`CLASS classWords+=ID*`) parses `axiom java.util.concurrent.atomic.AtomicInteger: class notnull send sync (...)` with zero grammar changes. Core `immutable` JDK types (`java.lang.String`, `java.time.*`, `java.nio.file.Path`, `java.math.BigInteger`, etc.) automatically cross both `Send` and `Sync`; concurrent and thread-safe JDK types (`java.util.concurrent.atomic.Atomic*`, `ConcurrentHashMap`, `CopyOnWriteArrayList`, `StringBuffer`, `PrintStream`) carry curated `send sync` axioms, while mutable non-thread-safe containers (`List`, `Map`, `Set`, `StringBuilder`) carry `send` only.

---

## 4. Effect System Integration (`threadsafe`)

### 4.1 Pure-by-Default Inference (`BIP043-D3`, `BIP043-D12`)

Consistent with Babble's pure-by-default effect discipline ([bip052_unified-call-contract-and-effect-checker.md](bip052_unified-call-contract-and-effect-checker.md), [bip053_unified-capabilities-alias-heap-and-typed-tree.md](bip053_unified-capabilities-alias-heap-and-typed-tree.md)):

1. **Internal Layer 1 trait `Effect.THREADSAFE` (`@THREADSAFE`) in `EffectSet`:**
   - **Concrete pure-by-default Babble functions** (`@HERMETIC @DETERMINISTIC`, no `io`/`volatile`/`mut` globals) are **automatically inferred `@THREADSAFE`** whenever:
     - every captured outer binding is non-reassigned (`def`) and capability-qualified `Sync` (`isQualSync`: inherently `Sync`, or `const shared`/`const unique` `Send`) — or a disjoint moved `mut unique` `Send` local (inside a single-shot `parallel (...)` branch); and
     - every callee invoked in the body is `@THREADSAFE` — or is a hermetic, deterministic `mut` call whose mutated targets are all exclusively locally owned by the current invocation (`ParallelEffectAnalyzer.isLocalMutCallThreadsafe`, covering both fresh local scratch containers and exclusive `mut` parameter targets like `p.integrate(dt)` inside `parallel.forEachMut`).
   - **Pure methods on `Send`/`Sync` interfaces (`BIP043-D12`):** Pure-by-default abstract and default methods declared inside an interface extending `Send` or `Sync` automatically include `@THREADSAFE`, eliminating redundant `threadsafe` annotations on interfaces like `Hittable`, `Material`, `Light`, and `Sdf`. Other function types that require thread-safety (such as `std/parallel` callback parameters) write `fn threadsafe (...)` or `fn io threadsafe (...)`.
   - **`io`, `volatile`, and `mut` functions** default to **not** `@THREADSAFE` and opt in explicitly with **`threadsafe`**:
     - `fn io threadsafe (...)` — verified to call only `threadsafe` callees and capture only `Sync` (or `const` `Send`) bindings (no unsynchronized mutable globals or `!Sync` captures).
     - `fn mut threadsafe (...)` — allowed on `Sync` receivers (e.g., curated Java axioms such as `def incrementAndGet: fn mut nothrow threadsafe (): int` on `AtomicInteger` and `def put: fn mut threadsafe (...): V?` on `ConcurrentHashMap`) and on exclusive `mut` parameter targets.
2. **Higher-order effect forwarding (`BIP017`):**
   `fn calling f` forwards `@THREADSAFE` alongside `@HERMETIC`/`@DETERMINISTIC`/`@NOTHROW` so higher-order helpers (`applyTwice`, `compose`, `std/parallel` combinators) preserve thread-safety polymorphically.
3. **Bytecode analyzer (`BIP019`):**
   `BytecodeEffectAnalyzer` conservatively never infers `threadsafe` on arbitrary Java methods with field writes, mutable `static` reads, or `native` calls — only on trivially pure stateless bytecode helpers whose callees are all `threadsafe`. Curated axioms in `babble-core/src/main/java/org/babblelang/axioms/` remain the authoritative source for JDK concurrency classes (`AxiomsTestCase` invariant preserved).

### 4.2 Subtyping

`@THREADSAFE` is a covariant guarantee on `EffectSet`:

$$\text{fn threadsafe } (\dots) \quad <:\quad \text{fn } (\dots)$$
$$\text{fn io threadsafe } (\dots) \quad <:\quad \text{fn io } (\dots)$$

---

## 5. Scoped Read-Only Borrowing & Disjoint In-Place Mutation of `mut unique` Collections

### 5.1 Scoped Read-Only Borrowing (`BIP043-D7`)

A mutable `list of T` or `array of T` (where `T: Sync`) is `Send`, **not** `Sync`, because in general another alias could mutate it while workers read it. Requiring `Sync` on every parallel input would force callers to call irreversible `freeze(xs)` (or copy `xs`) even when they own `xs` as `mut unique` and want to keep mutating it afterwards.

Because every construct in `BIP043` is **structured** (the caller blocks until all worker threads have joined) and takes read-only inputs as **`const borrowed`**:

- When a caller passes a **`mut unique`** binding `xs` (of a `Send` type whose read operations are `threadsafe`, such as `list of T` or `array of T` with `Sync` elements) into a structured read-only parallel slot (e.g., `parallel.map(xs, ...)`, or read-only capture in `parallel (...)`):
  1. `xs` is temporarily treated as **read-only and shared (`Sync`-view)** for the duration of the parallel construct — no sibling branch may mutate or `move` `xs`, nor return an alias to `xs` (`Cannot return scoped-borrowed outer variable 'xs' from parallel branch: use move(xs) or freeze(...)`).
  2. No other alias to `xs` exists (guaranteed by `mut unique`), and `const borrowed` prevents any worker from retaining `xs` past the join.
  3. Once the parallel construct joins, all workers are gone, so `xs` resumes its **`mut unique`** state in the caller.

This is the Babble counterpart to Rust's `std::thread::scope` / `rayon::par_iter(&xs)` borrowing `&Vec<T>` across threads for a bounded lexical scope (mechanically proved in Lean 4 `BabbleFormal.ParallelDRF.scoped_borrow_drf_and_unwritten`).

### 5.2 Disjoint In-Place Parallel Mutation (`BIP043-D7`, `BIP043-D13`)

`std/parallel` also provides in-place parallel mutators over caller-owned arrays and lists:

- `parallel.fill(dst, f)` — writes `dst.set(i, f(i))` across disjoint index partitions of `dst: mut array of T` or `dst: mut list of T` (`T: Send`), returning `void`.
- `parallel.mapInPlace(xs, f)` — replaces `xs.set(i, f(xs.get(i)))` across disjoint indices of `xs: mut array of T` or `xs: mut list of T` (`T: Send & Sync`), returning `void`.
- `parallel.forEachMut(move(xs), f)` — invokes `f(elem)` on each element of `xs: mut unique array of mut T` or `xs: mut unique list of mut T` (`T: Send`, `f: fn threadsafe (mut T): any?`), returning `mut shared array of mut T` / `mut shared list of mut T`.

**Why `parallel.forEachMut` is deeply race-free (`BIP043-D13`):** Under `BIP053`'s `AliasHeap`, transferring `move(xs)` into a `mut unique list of mut T` or `mut unique array of mut T` parameter enforces `AliasHeap.isDeeplyUnique` statically at every call site, rejecting both direct and transitive element aliasing (including aliases introduced through `list.set` or `array.set`). Combined with `std/parallel`'s disjoint index partitioning and `T: Send`, every worker receives exclusive mutable access to its own elements with zero locks and zero copying (proved in Lean 4 `BabbleFormal.ParallelDRF.disjoint_inplace_drf`).

---

## 6. Surface Syntax & Standard Library (`parallel (...)` & `std/parallel`)

### 6.1 Minimal `parallel (...)` Fork-Join Expression (`BIP043-D4`)

To support static K-way heterogeneous fork-join with named bindings and zero-ceremony `move(...)` of disjoint `mut unique` locals — without requiring one-shot `FnOnce` closures — `BIP043` adds a single predicate-free `SLL` expression form in [`Babble.g4`](../../../babble-core/src/main/antlr4/org/babblelang/parser/Babble.g4), alongside `if ... then (...)`, `while ... do (...)`, and `for ... in ... do (...)`:

```antlr
nonOrExpr
    : ...
    | PARALLEL NL* parallelBlock=block (NL* THEN NL* joinBlock=block)?  # parallelExpression
    ;
```

- **New lexer tokens:** Only `PARALLEL` (`parallel`) and `THREADSAFE` (`threadsafe`), both allowed in `memberName` so existing field/method names stay valid and `ParserGrammarTestCase` stays 100% pure-`SLL`.
- **Static rules (`BlockScopes`, `ExpressionTyper`, `ParallelEffectAnalyzer`):**
  1. **Branch forms & independence:** Each statement inside `parallelBlock` is either `def name [: type] = expr` or a bare expression (`var` bindings, generic `def name of T`, `def _ = ...`, and duplicate branch names are compile-time errors). All branches see the **outer** lexical scope only — no branch may reference a `def` declared by a sibling branch.
  2. **Disjoint ownership:** Each branch may read `Sync` outer bindings (including `const shared`/`const unique` `Send` values) or scoped-borrow a `mut unique` outer `Send` binding read-only (provided no sibling mutates or moves it), and may `move(...)` outer `mut unique` locals (of `Send` type) provided **no two branches move or use the same `unique` local**.
  3. **Thread-safety & `Send` results:** Each branch expression must be `@THREADSAFE` (either pure-by-default, calling `threadsafe` `io`/`mut` operations on `Sync` targets, or mutating locally owned / moved targets), its `def` result type must be `Send`, and it may not return an alias to a scoped-borrowed outer non-`Sync` local.
  4. **Join & `then` clause:**
     - With `then (...)`: all `def` results are joined and bound as immutable `def`s in `joinBlock`, preserving `unique` and freshness in the join scope (including inside loops, `BIP070-I1`), and the value of `parallel (...) then (...)` is the value of `joinBlock`.
     - Without `then (...)`: all branches execute in parallel (useful for `io threadsafe` sibling tasks or disjoint `mut` work) and the expression evaluates to `null`.
  5. **Control flow:** `return`, `break`, and `continue` inside a `parallel` branch may not cross the `parallel` boundary (`Cannot return out of a parallel branch`, `break outside of a loop`; `return` inside a nested lambda inside a branch is allowed). `recurse` is allowed inside `parallel` branches for divide-and-conquer parallel recursion (evaluated as a normal recursive call rather than a tail jump).

### 6.2 `std/parallel` Combinators (`BIP043-D4`, `BIP043-D5`, `BIP043-D9`, `BIP043-D13`, `BIP043-D14`)

[`std/parallel.ba`](../../../babble-core/src/main/resources/org/babblelang/std/parallel.ba) (portable sequential implementation) and [`std/parallel.jvm.ba`](../../../babble-core/src/main/resources/org/babblelang/std/parallel.jvm.ba) (JVM/Interpreter multi-threaded overlay) export identical overloaded signatures via `BIP021` across `range of int` (and `range of long` via `mapLong`), `list of T`, `array of T`, and primitive `array of int`/`long`/`double`, with optional named tuning parameters `threads: int = 0` and `chunkSize: int = 0` (`0` selects the adaptive default):

|          Function          |                                                                                                                                               Representative Implemented Signature                                                                                                                                                |                   Effect / Determinism                   |                                                                                  Notes                                                                                  |
|----------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|----------------------------------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `parallel.map` / `mapLong` | `def mapList of (T: Sync, U: Send) = fn threadsafe calling f (xs: list of T, f: fn threadsafe (T): shared U, threads: int = 0, chunkSize: int = 0): mut unique list of U` *(+ `range of int`, `array of T`, primitive `int`/`long`/`double` arrays; `mapLong` for `range of long`)*                                               | `@HERMETIC @DETERMINISTIC` *(polymorphic via `calling`)* | Preserves input index order; deterministic on success; accepts scoped `const borrowed` of `mut unique` inputs.                                                          |
| `parallel.filter`          | `def filterList of (T: Send & Sync) = fn threadsafe calling pred (xs: list of shared T, pred: fn threadsafe (T): bool, threads: int = 0, chunkSize: int = 0): mut unique list of T` *(+ `range of int`, `array of shared T`, primitive `int`/`long`/`double` arrays)*                                                             | `@HERMETIC @DETERMINISTIC` *(polymorphic via `calling`)* | Preserves input index order via per-chunk compaction.                                                                                                                   |
| `parallel.reduce`          | `def reduceList of (T: Sync, R: Send) = fn threadsafe calling (mapper, combine) (xs: list of T, seed: R, mapper: fn threadsafe (T): R, combine: fn threadsafe associative (R, R): R, threads: int = 0, chunkSize: int = 0): R` *(+ 3-arg direct overloads with `T: Send & Sync`, `range of int`, `array of T`, primitive arrays)* | `@HERMETIC @DETERMINISTIC` *(polymorphic via `calling`)* | Left-seed partition-tree fold (`combine(seed, treeFold(xs))`, `BIP043-D14`): preserves left-to-right order for any `associative` combiner with no identity requirement. |
| `parallel.fill`            | `def fillArray of (T: Send) = fn threadsafe calling f (dst: mut array of T, f: fn threadsafe (int): shared T, threads: int = 0, chunkSize: int = 0): void` *(+ `mut list of T`, primitive `mut array of int`/`long`/`double`)*                                                                                                    | `@HERMETIC @DETERMINISTIC` *(confined to `dst`)*         | Writes disjoint index partitions in place; caller keeps ownership of `dst`.                                                                                             |
| `parallel.mapInPlace`      | `def mapInPlaceArray of (T: Send & Sync) = fn threadsafe calling f (xs: mut array of T, f: fn threadsafe (T): shared T, threads: int = 0, chunkSize: int = 0): void` *(+ `mut list of T`, primitive `mut array of int`/`long`/`double`)*                                                                                          | `@HERMETIC @DETERMINISTIC` *(confined to `xs`)*          | Replaces elements across disjoint partitions in place.                                                                                                                  |
| `parallel.forEachMut`      | `def forEachMutArray of (T: Send) = fn threadsafe calling f (xs: mut unique array of mut T, f: fn threadsafe (mut T): any?, threads: int = 0, chunkSize: int = 0): mut shared array of mut T` *(+ `mut unique list of mut T`)*                                                                                                    | `@HERMETIC @DETERMINISTIC` *(confined to `xs`)*          | Disjoint exclusive `mut` access per element, gated by `AliasHeap.isDeeplyUnique` (`BIP043-D13`).                                                                        |
| `parallel.forEach`         | `def forEachList of (T: Sync) = fn io threadsafe calling f (xs: list of T, f: fn io threadsafe (T): any?, threads: int = 0, chunkSize: int = 0): void` *(+ `range of int`, `array of T`, primitive `int`/`long`/`double` arrays)*                                                                                                 | `io threadsafe` *(non-deterministic order)*              | Arbitrary concurrent side effects (`AtomicInteger`, `ConcurrentHashMap`, `println`); deterministic accumulation uses `reduce`, `fill`, or `forEachMut`.                 |

---

## 7. Determinism, Exceptions, and Structured Cancellation (`BIP043-D6`)

1. **Structured lifetime guarantee:** No worker thread spawned by `parallel (...)` or `std/parallel` may outlive the construct — whether it exits normally or via an exception.
2. **Fail-fast cancellation:** If any task throws an exception:
   - The runtime immediately signals cancellation to sibling tasks (setting the `AtomicBoolean` cancellation flag so unclaimed chunks are skipped immediately and interrupting running worker threads).
   - The caller waits for all active sibling tasks to finish before unwinding.
   - The first-observed throwable is rethrown unchanged (preserving checked Java exception types as well as Babble `exception`s per `BIP028`), with any additional sibling throwables attached as Java suppressed exceptions on the JVM.
3. **Deterministic-on-success semantics:**
   - Pure combinators (`map`, `mapLong`, `filter`, `reduce`, `fill`, `mapInPlace`, `forEachMut`) and pure `parallel (...)` expressions are **`@DETERMINISTIC`**: on every non-throwing run, their result is guaranteed identical to sequential execution regardless of thread count, scheduling, or backend (`interpret`, `-O0`, `-O1`, `-O2`, WebAssembly 3.0).
   - When multiple tasks throw concurrently, which exception wins is fail-fast (matching JDK `StructuredTaskScope`), avoiding the latency penalty of waiting for slow earlier tasks after a fast later task fails.

---

## 8. Execution Across Backends & Optimizer Synergy

```mermaid
flowchart TB
    SRC["Babble Source\nSend / Sync / threadsafe / parallel (...) / std/parallel"]
    FE["Shared Front-End Analysis\nTypeChecker + ModalKindTable (Send/Sync auto-derivation)\nEffectChecker + ParallelEffectAnalyzer (@THREADSAFE, scoped borrow, disjoint moves)\nCanonical AST-free TypedTree (BIP053-I1)"]
    SRC --> FE

    FE --> INTERP["Thread-Safe Interpreter\n(ThreadLocal InterpreterState, ConcurrentHashMap caches)\nReal parallel execution via PlatformRuntime"]
    FE --> HIR["Unified Structured HIR\nHirExpr.Parallel + std/parallel calls\n(future -O2 BIP042 PIPE_* fusion seam)"]

    HIR --> JVM["JVM Bytecode (HirEmitter)\nParallelSupport + PlatformRuntime adaptive dynamic chunking\nJDK 21: ForkJoinPool | JDK 28+: StructuredTaskScope"]
    HIR --> WASM["WebAssembly 3.0 (WasmProgramLinker)\nDeterministic sequential lowering\n(full static checks identical to JVM; worker pool in draft BIP072)"]
```

### 8.1 Thread-Safe `Interpreter` (`BIP043-I1`, `BIP043-D8`)

[`Interpreter`](../../../babble-core/src/main/java/org/babblelang/engine/impl/Interpreter.java) isolates per-thread evaluation state in `ThreadLocal<InterpreterState>` with `ConcurrentHashMap` site and enum caches, and executes `parallel (...)` branches through `PlatformRuntime.forkJoin` (propagating worker failure snapshots accurately for `BIP062` stack traces). Multi-threaded `parallel (...)`, `std/parallel`, and `examples/raytracer/raytracer_jvm.ba` run cleanly in `-Dbabble.mode=interpret`.

### 8.2 JVM `PlatformRuntime` Adaptive Chunking (`BIP043-I5`, `BIP043-D8`, `BIP043-D9`)

- **Adaptive dynamic chunking (`O(cores)` workers):** Rather than spawning one task per element (catastrophic for 1M-element loops) or statically dividing into `N = cores` rigid slices (poor load balance on uneven raytracer scanlines), [`ParallelSupport`](../../../babble-runtime/src/main/java/org/babblelang/runtime/jvm/ParallelSupport.java) delegates to [`PlatformRuntime.parallelFor`](../../../babble-runtime/src/main/java/org/babblelang/runtime/jvm/PlatformRuntime.java), spawning `O(cores)` workers that dynamically claim chunks (adaptive chunk size targeting `~4 * workers` chunks, overridable via `chunkSize:` and `threads:`).
- **Edition backends (`BIP018` `PlatformRuntime` `ServiceLoader` SPI in `babble-runtime`):**
  - **JDK 21 (`Jdk21PlatformRuntime`, implemented):** Backed by `ForkJoinPool` (handling nested parallelism such as `parallel (...)` inside `parallel.map` without fixed-pool deadlock via `inManagedPool()`; dedicated bounded `BabblePool` when `threads: N` is explicitly requested), implementing the exact chunk-claiming and CAS-once cancellation invariants proved in `formal/BabbleFormal/ParallelProtocol.lean`.
  - **JDK 25 (`BIP018-P2`):** Overrides `PlatformRuntime`'s ambient `ScriptRuntime` carrier (`BIP065-I1`) and `scoped def` propagation with `ScopedValue`.
  - **JDK 28+ (`BIP018-P3`):** Plugs in a `StructuredTaskScope` provider over `O(cores)` coarse workers and `parallel (...)` branches for native fail-fast cancellation, automatic `ScopedValue` inheritance, and structured thread dumps.

### 8.3 WebAssembly 3.0 & `babblebabble` Portability (`BIP043-D8`)

On `-target wasm-js` and `-target wasm-bare` (`BIP025`), `parallel (...)` and `std/parallel` run the **exact same front-end `Send`/`Sync`/`threadsafe` verification**, then lower cleanly to deterministic sequential execution (`parallel (...)` branches evaluated left-to-right, and portable [`std/parallel.ba`](../../../babble-core/src/main/resources/org/babblelang/std/parallel.ba) linked automatically). Portable programs — including the raytracer — therefore share one parallel source tree across JVM and WebAssembly without `#ifdef`-style forks. Multi-core worker-pool execution for `-target wasm-js` is proposed in [bip072_wasm-parallelism-on-workers.md](../01-drafts/bip072_wasm-parallelism-on-workers.md), and real JVM thread execution inside `babblebabble` is in progress in [bip070_real-threads-in-babblebabble.md](../03-in-progress/bip070_real-threads-in-babblebabble.md).

### 8.4 `-O2` Optimizer & `BIP042` E-Graph Pipeline Fusion

Because `std/parallel` combinators are pure-by-default library calls with explicit `associative` / `commutative` contracts, they align cleanly with [bip042_egraph-pipeline-rewrites.md](bip042_egraph-pipeline-rewrites.md)'s `HirPipelineLifter` seam so chained `parallel.reduce(parallel.filter(parallel.map(xs, f), p), seed, op)` pipelines can fuse into a single zero-intermediate-allocation parallel pass at `-O2` in a dedicated follow-up (`BIP043-D15`).

---

## 9. Decisions, Resolved Questions, and Implementation Summary

### 9.1 Settled Design Decisions (`BIP043-D1`–`D15`)

|        ID        |                                                                                                                                                                                                                Decision                                                                                                                                                                                                                |
|------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **`BIP043-D1`**  | **Structured data & task parallelism first:** Target deterministic fork-join combinators and structured task expressions with zero raw locks, mutexes, actors, or `async`/`await`.                                                                                                                                                                                                                                                     |
| **`BIP043-D2`**  | **Two auto-derived, erased TitleCase marker interfaces (`Send` & `Sync`):** Pure Babble types derive `Send`/`Sync` structurally via `ModalKindTable`; open interfaces enforce `extends Send`/`Sync` on all implementations and compose with `T: Bound` and `BIP022` intersections (`Hittable & Sync`); Java classes default conservatively to `!Send, !Sync` until axiomatized (`axiom ...: class send sync`) or declared `immutable`. |
| **`BIP043-D3`**  | **Pure-by-default `threadsafe` inference:** Pure-by-default Babble functions are automatically inferred `@THREADSAFE` when captures are capability-qualified `Sync` (or disjoint moved `mut unique` `Send` in `parallel (...)`) and all callees are `threadsafe` (or hermetic `mut` on exclusively locally owned targets); `io`, `volatile`, `mut`, and Java axioms opt in explicitly with `threadsafe`.                               |
| **`BIP043-D4`**  | **Minimal `parallel (...) [then (...)]` fork-join + `std/parallel` combinators:** Add a single pure-`SLL` `parallel (...) [then (...)]` expression (direct named bindings and disjoint `move(...)` of `mut unique` locals) alongside `std/parallel` data combinators; omit `parallel for` loop syntax.                                                                                                                                 |
| **`BIP043-D5`**  | **Defer dynamic `std/parallel.scope`:** Keep v1 free of `Scope` / `Task of T` handle types; `std/parallel.scope` remains a clean additive extension if dynamic/racing tasks are needed later.                                                                                                                                                                                                                                          |
| **`BIP043-D6`**  | **Fail-fast structured cancellation, deterministic on success:** Sibling tasks are cancelled and joined before exiting on any exception (matching JDK `StructuredTaskScope`); pure combinators (`map`, `mapLong`, `filter`, `reduce` requiring `associative`, `fill`, `mapInPlace`, `forEachMut`) are `@DETERMINISTIC` on success.                                                                                                     |
| **`BIP043-D7`**  | **Scoped read-only borrowing + disjoint in-place mutation of `mut unique` collections:** Structured parallel calls may borrow caller-owned `mut unique` collections read-only (`const borrowed`, returning `mut unique` after join) and mutate arrays/lists in place across disjoint indices (`parallel.fill`, `parallel.mapInPlace`, `parallel.forEachMut`).                                                                          |
| **`BIP043-D8`**  | **Full 3-target portability & adaptive `PlatformRuntime` chunking:** Identical compile-time checks across all targets; real parallel execution on thread-safe `Interpreter` and JVM (`ForkJoinPool` on JDK 21 → `StructuredTaskScope` over `O(cores)` dynamic work-claiming chunks on JDK 28+, with optional `threads:` / `chunkSize:` args); deterministic sequential lowering on WebAssembly 3.0.                                    |
| **`BIP043-D9`**  | **`parallel.forEach` is `io threadsafe`:** Accepts any `io threadsafe` callback (`AtomicInteger`, `ConcurrentHashMap`, `println`) with non-deterministic execution order; deterministic accumulation uses `parallel.reduce` (`associative`), `parallel.fill`, or `parallel.forEachMut`.                                                                                                                                                |
| **`BIP043-D10`** | **Final marker names (`Send` and `Sync`, settling `BIP043-Q1`):** Retain the terse, widely recognized TitleCase marker names `Send` and `Sync` as erased built-in structural interfaces.                                                                                                                                                                                                                                               |
| **`BIP043-D11`** | **Independent `Send`/`Sync` with `const` + `Send` → `Sync` (settling `BIP043-Q2`):** `Send` and `Sync` remain independent structural markers (`ModalKindTable`), while any `const` capability (`const shared`, `const unique`) combined with `Send` satisfies `Sync` (`BIP053` 2×3 grid, proved in Lean 4 `BabbleFormal.ModalKind.const_shared_send_is_sync`).                                                                         |
| **`BIP043-D12`** | **Pure methods on `Send`/`Sync` interfaces default to `threadsafe` (settling `BIP043-Q3`):** Pure-by-default abstract and default methods declared inside an interface extending `Send` or `Sync` automatically include `@THREADSAFE`, eliminating redundant annotations on interfaces like `Hittable`, `Material`, `Light`, and `Sdf`.                                                                                                |
| **`BIP043-D13`** | **Deep uniqueness for `forEachMut` via `BIP053` `AliasHeap.isDeeplyUnique` (settling `BIP043-Q4`):** `std/parallel.forEachMut` takes `mut unique list of mut T` or `mut unique array of mut T` (returning `mut shared`), enforcing `AliasHeap.isDeeplyUnique` at every call site so direct and transitive element aliasing is rejected statically.                                                                                     |
| **`BIP043-D14`** | **Left-seed partition-tree `reduce` (settling `BIP043-Q5`):** `std/parallel.reduce` folds non-empty partitions directly with the `associative` combiner and applies `seed` once on the left (`combine(seed, treeFold(xs))`), avoiding any monoid-identity requirement while remaining provably equivalent to sequential left-fold across arbitrary binary trees (Lean 4 `BabbleFormal.ParallelDRF.arbitrary_tree_reduce_eq_foldl`).    |
| **`BIP043-D15`** | **Defer `-O2` `BIP042` parallel E-graph fusion (settling `BIP043-Q6`):** Keep `-O2` `PIPE_*` parallel combinator fusion as a dedicated follow-up pass once `std/parallel` stabilizes.                                                                                                                                                                                                                                                  |

### 9.2 Resolved Open Questions (`BIP043-Q1`–`Q6`)

All six open questions (`BIP043-Q1`–`Q6`) are settled as `BIP043-D10`–`D15` above.

### 9.3 Implemented Phases (`BIP043-I1`–`I6`, Landed in `RM042`)

1. **`BIP043-I1` — Thread-Safe `Interpreter` & Runtime Cache Audit:**
   Replaced the mutable current-scope field in `Interpreter` with `ThreadLocal<InterpreterState>`, converted site and enum caches to `ConcurrentHashMap`, and verified multi-threaded differential execution (including `examples/raytracer/raytracer_jvm.ba` with `threads > 1` in `-Dbabble.mode=interpret`).
2. **`BIP043-I2` — Structural `Send` / `Sync` Marker Interfaces & Java Axioms:**
   Implemented coinductive auto-derivation in `ModalKindTable` (`sendKindOf`, `syncKindOf`, `isQualSync`), interface `extends Send`/`Sync` enforcement in `MemberTypes`, `BIP022` intersection support, `BIP053` `const` + `Send` → `Sync` synergy, compile-time rejection of runtime `is`/`as` on `Send`/`Sync`, and curated `send`/`sync` axioms under `babble-core/src/main/java/org/babblelang/axioms/java/` (`java.util.concurrent.*`, `java.util.concurrent.atomic.*`, `java.lang.*`, `java.io.*`, `java.util.*`, and `immutable` JDK classes).
3. **`BIP043-I3` — `@THREADSAFE` Effect Inference, `BIP017` Forwarding & Scoped `unique` Borrowing:**
   Added `THREADSAFE` lexer token and `Effect.THREADSAFE`, pure-by-default inference, pure method defaults on `Send`/`Sync` interfaces (`BIP043-D12`), explicit `io`/`volatile`/`mut` `threadsafe` checking, `isLocalMutCallThreadsafe`, `fn calling f` forwarding, scoped `const borrowed` access to `mut unique` locals across structured parallel boundaries, and `AliasHeap.isDeeplyUnique` enforcement for `forEachMut` (`BIP043-D13`).
4. **`BIP043-I4` — `parallel (...) [then (...)]` Expression Across All Stages:**
   Added pure-`SLL` `parallel` syntax to `Babble.g4`, `Formatter`, `BabbleSession.classify`, `BlockScopes`, `Resolver`, `TypeChecker`/`ExpressionTyper`, `TypedTree`, `ParallelEffectAnalyzer` (sibling independence, scoped-borrow escape prevention, and disjoint `mut unique` moves; later refined for fresh join-block results in `BIP070-I1`), `Interpreter`, `HirExpr.Parallel`, JVM `HirEmitter` (via `ParallelSupport.forkJoinCallables` and `PlatformRuntime`), and sequential WebAssembly 3.0 lowering (`WasmFuncEmitter`), backed by `.batest.md` specs and `hir`/`wat` goldens (`control/parallel_fork_join.batest.md`, `compiler/parallel_hir.batest.md`).
5. **`BIP043-I5` — `std/parallel` Combinators & `PlatformRuntime` Adaptive Chunking:**
   Shipped portable `std/parallel.ba` and JVM/Interpreter overlay `std/parallel.jvm.ba` (`map`, `mapLong`, `filter`, `reduce`, `forEach`, `fill`, `mapInPlace`, `forEachMut`) backed by `ParallelSupport` and `PlatformRuntime`'s adaptive dynamic chunking on JDK 21 `ForkJoinPool` (with `ServiceLoader` SPI ready for JDK 25 `ScopedValue` and JDK 28+ `StructuredTaskScope`), covered by `std/parallel.batest.md` and `compiler/portable_parallel_and_std.batest.md`.
6. **`BIP043-I6` — Raytracer Migration, Adversarial Soundness Probes & Formal Proofs (`BIP046-I4`):**
   Migrated `examples/raytracer` to verified `std/parallel.map` and `Send`/`Sync` interfaces (`examples/raytracer/core/interfaces.ba`, `examples/raytracer/io/jvm/png.ba`) with byte-identical `scene.ppm` across `interpret`, `-O0`, `-O1`, `-O2`, and `wasm-js`; added adversarial data-race and escape specs in `babble-tests/src/test/batest/soundness/parallel_drf_escapes.batest.md` and `java/parallel_jvm_sync.batest.md`; and mechanized DRF, `ModalKindTable`, `reduce` equivalence, and chunking/cancellation proofs in Lean 4 under `formal/BabbleFormal/` (`BIP046-I4`).
