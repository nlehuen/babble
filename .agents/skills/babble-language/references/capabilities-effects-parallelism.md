# Reference Capabilities, Effects, Parallelism & Java Axioms

Back to [Babble Language Guide](../SKILL.md).

## 1. The 2×3 Reference Capability Grid (`BIP053`, `BIP044`)

Capabilities live **on types only** (`x: mut shared T`, never `mut shared x: T`) and are orthogonal to Data Types:

|                           Position                           |           Bare `T`            |         `mut T`          |           `shared T`            | `mut shared T` |   `unique T`   | `mut unique T` |
|--------------------------------------------------------------|-------------------------------|--------------------------|---------------------------------|----------------|----------------|----------------|
| **Param / Return / Annotated local**                         | `const borrowed`              | `mut borrowed`           | `const shared`                  | `mut shared`   | `const unique` | `mut unique`   |
| **Stored heap** (fields, globals, collection/array elements) | **`const shared`**            | **`mut shared`**         | `const shared`                  | `mut shared`   | ❌              | ❌              |
| **Read-only view type arg** (e.g. `xs: list of T`)           | `const borrowed` (covariant!) | `mut shared` (invariant) | `const shared` (storable reads) | `mut shared`   | ❌              | ❌              |

*(Unannotated `def x = e` infers capability directly from `e`: `Box()` → `mut unique`; `freeze(x)` → `const unique`.)*

*(Exception to the ❌ for stored positions: a `private` instance field may be `unique` or `mut unique`, see rule 2.)*

**Return-type & storing-parameter rules of thumb:**
- **Returns:** Bare `: T` in return position means `const borrowed` (non-storable). Deeply immutable types (scalars, `enum`, `def`-only `record`/`class`) cross freely with bare `: T`, while factories returning heap objects (`list`, `map`, `array`, `tensor`, mutable `class`) or getters returning stored generic elements for callers to store should annotate `: shared T`, `: unique T`, `: mut unique T`, or `: mut shared T` (or omit the return type on non-exported helpers to infer it).
- **Stored parameters:** Bare `T` in parameter position is also `const borrowed` and cannot be stored in a field or collection (`const shared`). Annotate generic or heap parameters (and callback return types) that will be stored as `shared T` (e.g., `def push = fn mut (v: shared T): void`, `def map of U = fn (f: fn (T): shared U): Box of U`).

**The 6 rules that make capabilities effortless:**

1. **Mode crossing:** Deeply immutable types (all 11 scalars, `null`, `range`, `enum`, `flagset of E`, non-capturing `record`s with no `mut` fields, `def`-only `class`es with no `var`/`mut` fields, non-empty `sealed interface`s whose permitted subtypes are all deeply immutable (`BIP099`), `immutable` Java classes) cross all 6 cells automatically—never write capability keywords on them (`mut flagset of E` is a compile error).
2. **Transferring sole ownership with `move(x)`:** `move(x)` consumes a named `unique` local binding (`mut unique` or `const unique`) to transfer sole ownership into a `unique` parameter, return, or in-place reuse call (e.g., `list(from: move(xs))`, `buildBvh(move(leftItems))`). Reading `x` after `move(x)` is a compile error; collection elements, globals, and public or static fields are never `unique`. **Private unique fields (`BIP109`):** to update a long-lived tensor or array in place, declare `private var buf: unique tensor? of (...) = null` and write `def b = move(this.buf) otherwise (...)`, then `this.buf = move(b).sliceUpdate(...)` in a `fn mut` method. `move(this.buf)` leaves `null` in the field, so its type must be nullable, and it is the only way to read it. A `private def` unique field (any record field) only lends its value (`this.buf` is `mut borrowed` in a `fn mut`). (`freeze(x)` already consumes `x`, so write `freeze(x)`—never `freeze(move(x))`, which triggers `W0004`.)
3. **Build mutably, then `freeze` to share:** **`mut shared ⇒ const shared` is forbidden** (mutable aliases could still mutate it). Construct a fresh `mut unique` graph inside a pure function—its fields and elements may freely hold already-`const shared` subgraphs (`BIP101`), and reading a `const shared` element back out of a `java.util` list/set/map (`m.get(k)`, `m.put(k, v)`) returns an independent `const shared` value without tainting the container's uniqueness before `freeze` (`BIP100`; live `Map.Entry` / iterator handles on a mutable map stay tied to the container). Call `freeze(x)` (implicit on temporaries, including fresh temporary branches of `if`/`match`/`otherwise` in `: shared ...` target positions per `BIP099`) to turn `mut unique` into `const unique` → `const shared` (deeply immutable, zero-cost runtime no-op). Read-only views (`entrySet`, `keySet`, `values`, `subList`, `head*`/`tail*`/`sub*`, `reversed`) over a `const shared` container are also `const shared` (`BIP101`), so copying entries out of a `const shared` map works directly.
4. **`const borrowed` unlocks covariance:** A `const borrowed` parameter, return, or annotated local (`def xs: list of Animal = if ... then (a) else (list(b))`, `BIP099`) accepts `list of Dog`, `list of shared Animal`, and `list of mut Dog` safely across `if`/`match`/`otherwise` branches (and unannotated branch joins over containers differing in element capability, such as `list of Blob` vs. `list of mut Blob`, join automatically to a read-only `const borrowed` view, `BIP032`); `mut list of mut Animal` and `shared list of Animal` remain invariant to prevent heap pollution.
5. **Exclusivity, field-disjoint `this` footprints & borrow liveness:** Passing two aliasing arguments to a call where one is `mut` is rejected (`a.addFrom(a)`), while intra-class calls and frame-local `fn mut` callbacks touching disjoint fields of `this` (`this.summaries` vs `this.cache`) pass exclusivity automatically (`BIP101`). While a returned `borrowed` reference or in-flight operand points into `u`, `u` cannot be moved or frozen—no lifetime annotations needed.
6. **Closures & local classes derive capability from captures:** Capturing only `def` bindings of `const shared`/deeply immutable values yields a `const shared` pure closure (and reading deeply-immutable `const shared` module exports or `static` constants is pure without `volatile`, `BIP101`). Capturing any `mut` ref or **any `var` (even read-only)** makes the closure `mut`:
   - **Frame-local closures** passed directly to a `calling`/borrowed callback stay **pure** even when reading or writing a `var` in the enclosing frame (`forEach(xs, fn (x: int) -> (total += x))`).
   - **Escaping closures** (returned, stored in fields/collections, or capturing a module-level `var`) require `volatile` to read a reassigned/module `var` and `io` to write it, and have capability `mut shared`—so a factory returning one for storage must annotate `: mut shared fn ...`.
   - A closure that changes `this` inside a `mut` method or `init` constructor is written `fn mut`: `each(n, fn mut (i: int) -> (this.step(i)))`, where `each` declares `calling f`.
   - Capturing a `borrowed` binding keeps a closure or local class frame-local (`borrowed`), enabling zero-copy `Iterable.iterator()` classes.

```babble
def buildIndex = fn (): unique map of (string, int) -> (
    def m = map of (string, int) ()   # inferred `mut unique`; hermetic mutation allowed in pure fn!
    m.put("ok", 200)
    freeze(m)                         # deep-uniqueness check proves sole ownership -> `const unique`
)
def index: shared map of (string, int) = buildIndex()  # deeply immutable, freely shared & Sync
```

---

## 2. Function Effects, Algebraic Laws & `calling` (`BIP017`, `BIP052`)

**Exact grammar order for `fn`/`init` modifiers (`docs/GRAMMAR.md`—out-of-order modifiers fail parse):**

```text
fn [of TypeParams] [axiom] [const|mut] [borrowed|shared] [pure|volatile|io] [nothrow] [threadsafe]
   [idempotent|commutative|associative|monotone|injective]*
   [calling f | calling (f, g)] (params): Ret -> (body)
```

- **Pure-by-default & `fn axiom`:** Omit `pure` on normal functions (`fn pure` without `axiom` is a compile error). Add **`volatile`** for non-deterministic read-only work (clocks, reading outer `var`/mutable globals), **`io`** for I/O or external writes, **`fn mut`** for mutating `this`, and **`nothrow`** / **`threadsafe`** when required by a contract. When trusting an unverified law with **`fn axiom`**, default `pure` and `threadsafe` inference is disabled (and `fn axiom io` is forbidden)—spell every effect you need explicitly (e.g., `fn axiom pure threadsafe associative (a: float, b: float): float -> (a + b)` for `par.reduce` over floats).
- **Inferred & verified automatically on Babble bodies:** `nothrow`, `@TERMINATING`, `threadsafe` (on pure-by-default functions with `Sync` captures and `threadsafe`/local-`mut` callees), and algebraic traits (`idempotent`, `commutative`, `associative`, `monotone`, `injective`). Structured `nothrow` inference (`BIP096`) covers non-zero divisor guards (`if y != 0`, `match`), counted loops and index/length-alias guards (`def n = c.size(); for i in 0..<n`, `if i >= 0 and i < c.size()`) over `array`, `slice`, `string`, and concrete `list`, plus operations and non-mutating `for` loops on concrete-default `list`/`set`/`map`/`entry` bindings with `nothrow`-keyed equality/hashing (open collection interface parameters `BIP106`, `sortedset`/`sortedmap`, and `subList`/`subMap` views stay `may-throw`); inspect inferred effects with `babble -effects [-O2] <file.ba>`. Writing an algebraic modifier explicitly triggers static verification (`E0309` on unprovable bodies, such as wrapping `int` arithmetic for `monotone` or IEEE-754 `float`/`double` `+` for `associative`). Argument guards that throw keep `commutative` when they treat both parameters alike: `if x < 0 or y < 0 then (throw exception("negative"))`, or one guard for each (`BIP096`).
- **Effect-polymorphic higher-order functions (`BIP017`):** Use `calling f` on borrowed callbacks so one function works for pure, `io`, `nothrow`, `threadsafe`, and frame-mutating callers alike:

  ```babble
  def forEach of T = fn calling f (xs: Iterable of T, f: fn (T): any?): void -> (
      for x in xs do (f(x))
  )
  ```

  For returned effect-polymorphic wrappers (`compose`), keep callbacks bare (`const borrowed`—`shared` fails `E0306`), **omit** `calling` on the outer function, and place `calling (f, g)` on the **returned closure** and its return type (the returned closure is `const borrowed`, callable/forwardable but not storable):

  ```babble
  def compose of (A, B, C) = fn (f: fn (A): B, g: fn (B): C): fn calling (f, g) (A): C -> (
      fn calling (f, g) (a: A) -> (g(f(a)))
  )
  ```

  *(To return a **storable** closure for fields or collections, take `shared fn ...`, omit `calling`, and return `: shared fn ...` or `: mut shared fn ...`.)*

---

## 3. Verified Structured Parallelism (`BIP043`, `BIP078`)

Babble delivers Lean-4-verified data-race-free parallelism with zero locks or `async`/`await` (runs on threads on JVM & Interpreter, deterministic sequential lowering on Wasm):

- **`Send` & `Sync`** are pre-bound, erased, auto-derived marker interfaces (`T: Send`, `interface Hittable extends Sync`, `any & Sync`). They admit `null`, so they convert to `any?`, not `any`; `any & Send` is non-null, and `v != null`, `v!` or `v otherwise d` narrows a `Send` to it. Any `const shared T` (with `T: Send`) is automatically `Sync`. Pure Babble `record`s and `def`-only `class`es of `Send` fields are `Send & Sync`; mutable collections are `Send` but not `Sync` until frozen.
- **Fork-join `parallel (...) [then (...)]`:** Each top-level statement inside `parallel (...)` runs as an independent concurrent branch (`def` bindings are visible only inside the optional `then (...)` join block; omitting `then (...)` evaluates to `null`). Every branch must be `threadsafe`, every `def` result must be `Send`, and siblings may share `Sync` bindings, scoped-borrow caller-owned `mut unique` `Send` bindings read-only, or `move(...)` disjoint `mut unique` `Send` locals:

  ```babble
  parallel (
      def left = buildBvh(move(leftItems))
      def right = buildBvh(move(rightItems))
  ) then (
      BvhNode(freeze(left), freeze(right))
  )
  ```
- **Implicit scoped `const borrowed` parallel captures (`BIP078`):** Any `borrowed fn threadsafe` callback (such as `std/parallel` combinators) automatically demotes read-only captured local `mut` bindings to `const borrowed` (`Sync`) for the call's duration and restores `mut` on return—no defensive `.copy()` or `freeze()` needed.
- **`std/parallel` combinators (`def par = import("std/parallel")`):**
  - Pure order-preserving: `par.map`, `par.mapLong`, `par.filter`, `par.reduce(xs, seed, [mapper,] combine)` (requires `associative` `combine`, no identity needed).
  - Zero-alloc disjoint in-place writes: `par.fill(dst, fn threadsafe (i: int) -> (...))`, `par.mapInPlace`, `def xs2 = par.forEachMut(move(xs), ...)` (takes `mut unique` list/array of mutable `mut T` elements, consumes `xs`, and returns `mut shared`), **`par.forEachChunkMut(dst, chunkSize, fn threadsafe (chunkIdx: int, out: mut slice of T): void -> (...))`** (primitive arrays or `mut array of shared T`; `chunkIdx` is the 0-based chunk index so element start offset is `chunkIdx * chunkSize`), and `par.forEachChunkMutUnique` for `mut unique array of mut T`.
  - Concurrent side effects: `par.forEach(xs, fn io threadsafe (...) -> (...))` (e.g., with `AtomicInteger`/`ConcurrentHashMap`).

---

## 4. Java Interop & `axiom` Declarations (`BIP019`, `BIP030`)

Java classes under `java.*` and `javax.*` are directly reachable; other root packages use `import("org")`. Babble functions convert automatically to Java SAM functional interfaces (`LambdaMetafactory`), and Babble classes can `implements` Java interfaces. Unannotated Java reflection returns default conservatively to `T?`; curated axioms and JSpecify/`@NotNull` annotations tighten them.

Declare trusted contracts on Java classes/methods or host bindings with `axiom`:

```babble
axiom java.lang.Math.sqrt: fn nothrow foldable (a: double): double

axiom java.util.concurrent.atomic.AtomicInteger: class notnull send sync (
    def get: fn volatile nothrow threadsafe (): int
    def incrementAndGet: fn mut nothrow threadsafe (): int
) static (
    def new: fn nothrow fresh (initialValue: int)
)

# Keep bytecode-inferred effects (`...`) while stating explicit nullability (`!` / `?`):
axiom java.util.UUID: class (
    def toString: fn ...: string!
)
```

- **Axiom modifiers:** `notnull` (unannotated reference types in the class default to non-null), `immutable` (deeply immutable, crosses modes & `Send`/`Sync`), `send`/`sync` (thread-safety markers), `fresh` (returns a freshly allocated `mut unique` object), `foldable` (eligible for compile-time constant folding), and `def new:` (constructor contracts inside `static (...)`).
- In Java axioms, every concrete reference type must be marked `!` or `?` unless `class notnull` sets the non-null default. Unparameterized raw Java containers (such as `java.util.Properties`) count as holding unordered `any` keys (`toString()`, `hashCode()`, and iteration require `volatile`, whereas keyed lookups like `getProperty` and `size` stay `pure`). Inspect effective curated/inferred axioms, and which facts are verified from bytecode or only trusted, with `java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar -axioms java.util.ArrayList`. An axiom that the bytecode disproves on every normal path (including `class immutable` and `calling`) is an error (`E0501`, `BIP054-I2`, `BIP054-I4`).
- **Unknown Java calls are `io` and keep their arguments** (`BIP054-I3`, `BIP054-I4`). Bytecode inference covers static, private and final methods, final classes, objects constructed in the same function, and single concrete classes returned by closed/exact factories (`BIP054-D8`). `final` Java classes with all-`final` deeply immutable fields and non-leaking constructors (such as `LocalDate`, `String`, and boxed scalars) are verified `immutable` (`Send`/`Sync`). A call to any other overridable Java method needs an axiom to be pure, for example on a parameter of a non-final class.
- **Java callback thread-safety (`BIP054-D10`):** A Babble callback (closure, `overload`, SAM-implementing class/record, or adapted `SAM(f)` / `f as SAM` / implicit `SAM` binding) passed to a Java SAM parameter that is neither proved/curated synchronous (`calling`) nor declared `threadsafe` — such as `Thread(...)` or `Arrays.parallelSetAll(...)` — or stored directly into a Java field must be `threadsafe` with `Sync` captures (`E0311`). Synchronous methods like `String.transform`, `Arrays.setAll`, `Map.compute*`/`merge`, and `Optional.map` accept non-`threadsafe` callbacks.
