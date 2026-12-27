# BIP097: Type-Safe Adjoint Objects for Third-Party Class Extension

|                   |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                       |
|-------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**           | 097                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   |
| **Date**          | 2026-12-26                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                            |
| **Status**        | Decided (`BIP097-D1`–`BIP097-D12` settled; `BIP097-Q1`–`BIP097-Q16` resolved; `BIP097-P1`–`BIP097-P5` planned)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                        |
| **Depends on**    | Pure-Java Pratt parser & `org.babblelang.ast` ([bip015_ast-in-the-front-end.md](../04-implemented/bip015_ast-in-the-front-end.md)), verified structured parallelism ([bip043_parallelism.md](../04-implemented/bip043_parallelism.md)), 2×3 reference capabilities & `AliasHeap` ([bip053_unified-capabilities-alias-heap-and-typed-tree.md](../04-implemented/bip053_unified-capabilities-alias-heap-and-typed-tree.md)), eleven-engine matrix ([bip067_eleven-engine-batest-matrix.md](../04-implemented/bip067_eleven-engine-batest-matrix.md)), `babble-syntax` & `babble-lsp` ([bip086_babble-lsp-and-wasm.md](../04-implemented/bip086_babble-lsp-and-wasm.md)), and orthogonal core `HIR` ([bip091_orthogonal-core-hir-and-pass-unification.md](../04-implemented/bip091_orthogonal-core-hir-and-pass-unification.md))                                                                                                                                                                                                                                                                                                         |
| **Amends**        | Object model ([bip002_object-model.md](../04-implemented/bip002_object-model.md)), WebAssembly 3.0 backend ([bip025_compile-to-wasm.md](../04-implemented/bip025_compile-to-wasm.md)), `babblebabble` ([bip035_babblebabble.md](../04-implemented/bip035_babblebabble.md)), Babble hierarchies reference ([bip044_babble-hierarchies.md](../05-reference/bip044_babble-hierarchies.md)), idiomatic JVM codegen ([bip065_idiomatic-jvm-codegen-and-synthetic-cleanup.md](../04-implemented/bip065_idiomatic-jvm-codegen-and-synthetic-cleanup.md)), grammar consistency ([bip069_grammar-consistency-and-readability.md](../04-implemented/bip069_grammar-consistency-and-readability.md)), and orthogonal core `HIR` ([bip091_orthogonal-core-hir-and-pass-unification.md](../04-implemented/bip091_orthogonal-core-hir-and-pass-unification.md))                                                                                                                                                                                                                                                                                     |
| **Scope**         | First-class, capability-sound **adjoint objects** allowing third-party modules to attach typed, opaque per-instance state to existing top-level Babble `class`es (including parametric generic classes `Box of T`) without modifying the target class or weakening `record` value semantics, `BIP053` deep immutability (`freeze`), or `BIP043` Data-Race Freedom: `def`-bound `adjoint [var] for Target (factory)` declarations, hybrid static declaration + module-init registration, eager post-constructor initialization with atomic CAS lazy backfill for pre-existing instances, strictly `pure` + `nothrow` + `threadsafe` + `@TERMINATING` factories, owned (`unique V`) or deeply immutable (`const shared V`) slot storage, capability-attenuable typed handles (`adjoint of (Target, V)` / `adjoint var of (Target, V)` with `get`, `set`, `replace`, `readOnly`), deterministic cycle detection, embedded nullable `$adjoints` slot arrays with closed-world AOT/WasmGC direct-field flattening, and full parity across `Interpreter`, JVM (`-O0`/`-O1`/`-O2`), WebAssembly 3.0 (`-O0`/`-O1`/`-O2`), and `babblebabble`. |
| **Compatibility** | Purely additive except for reserving one new keyword `adjoint` (`adjoint` remains valid as a `memberName` per `BIP069-D10` and is rejected as a bare local variable name via `E0126`). Zero behavioral or layout changes to `record`s, `enum`s, or existing `class`es in closed-world AOT/WasmGC builds with zero adjoints; zero extra heap allocation on open-world `class`es with zero registered adjoints. `babble-runtime` remains strictly `java.base`-only (`RuntimeBoundaryTestCase`).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |

---

## 1. Motivation & Architectural Context

Babble's object model ([BIP002](../04-implemented/bip002_object-model.md)) is intentionally **closed**: a class's members are fixed by its declaration and there is no class inheritance. Closed classes enable flat JVM/WasmGC layouts, fast virtual/interface dispatch, sound `ModalKindTable` analysis, and `ClassSroaHelper` scalar replacement.

However, closed classes create recurring friction whenever a **third-party library** wants to associate per-instance state with instances of an existing upstream `class` it does not control—for example:

- A compiler or graph-analysis pass attaching derived metadata, visited marks, or lowered IR handles to upstream AST/IR `class` nodes.
- A renderer, physics engine, or debugger attaching per-entity bounding state, GPU/audio handles, or profiling counters to domain `class`es defined in another module.
- An application framework attaching lifecycle state, validation caches, or transaction tags to third-party model `class`es without polluting the upstream API.

Today, third-party authors face two unsatisfying workarounds:

1. **Wrapper classes (`class (def inner: Target, var extra: V)`):** Breaks object identity (`same`), breaks existing references held by upstream code, forces boilerplate delegation of every method and interface, and cannot be retrieved when upstream code hands back a bare `Target`.
2. **External side-maps (`map of (Target, V)`):** Leaks memory unless backed by weak references (which WebAssembly 3.0 `WasmGC` and `WASM_BARE` `babblebabble` do not have natively, and which still leak on Java's `WeakHashMap` whenever `V` retains a strong reference back to `Target`), requires hashing/synchronization on every lookup, and introduces global mutable state that breaks pure functions and `BIP043` `parallel (...)`.

**Adjoint objects** solve this cleanly as a first-class language feature built directly on Babble's three static hierarchies ([BIP044](../05-reference/bip044_babble-hierarchies.md)):

- **Opaque to the original class:** The target class never sees adjoints in `obj.x`, `toString`, `==`, `same`, or `classof`, and independent libraries can never collide on member names.
- **Type-safe and capability-attenuated:** Each adjoint declaration yields a strongly typed handle (`adjoint of (Target, V)` or `adjoint var of (Target, V)`). Only holders of the handle can read or update the slot, governed by ordinary lexical/module `export` visibility.
- **Sound under `BIP053` and `BIP043` without whole-program knowledge:** Because factories are strictly `pure` + `nothrow` + `threadsafe` + `@TERMINATING`, stored values are exclusively owned (`unique V`) or deeply immutable (`const shared V`), and writes require `mut` on the target instance, upstream modules can freely call `Target(...)`, `freeze(obj)`, and `parallel (...)` without knowing which third-party adjoints will later attach to `Target`.
- **Portable across JVM, WebAssembly 3.0, and `babblebabble`:** Embedded nullable slot arrays (flattened into direct typed fields in closed-world AOT/WasmGC) give O(1) access, automatic GC reclamation alongside `obj` (even with cycles), and zero reliance on JVM-only weak references.

---

## 2. Design Overview & Examples

```babble
# Module A (upstream library — knows nothing about Module B)
export def Point = class (def x: double, def y: double) ()           # def-only (ModalKind.ALWAYS)
export def Node = class (def id: int, var label: string) ()          # mutable class
export def Box of T = class (var item: T) ()                         # generic mutable class

# Module B (third-party library attaching adjoints to Module A's classes)
def a = import("a.ba")

# 1. Read-only (`def`) adjoint — allowed on any class, including def-only immutable classes.
#    Factory parameter type is inferred as `const borrowed a.Point`.
export def normSq = adjoint for a.Point (fn (p) -> (p.x * p.x + p.y * p.y))

# 2. Mutable (`var`) adjoint holding an owned mutable container (`unique list of int`).
#    Keep the writable handle private and export a read-only view (`adjoint of ...`).
def nodeTags = adjoint var for a.Node (fn (n) -> (list()))
export def publicNodeTags: adjoint of (a.Node, list of int) = nodeTags.readOnly()

# 3. Parametric adjoint on a generic class (`Box of T`).
export def history of T = adjoint var for a.Box of T (fn (b) -> (list()))

# Usage inside Module B:
def p = a.Point(3.0, 4.0)
assert(normSq.get(p) == 25.0)

def n = a.Node(1, "root")                # `nodeTags` factory runs eagerly after `Node`'s constructor
nodeTags.get(n).add(42)                  # `n` is `mut unique` -> `get(n)` returns `mut borrowed list of int`
def old: unique list of int = nodeTags.replace(n, list(100))
assert(old.get(0) == 42)
nodeTags.set(n, list(7, 8))              # moves a fresh `unique list of int` into the slot

def frozenNode: shared a.Node = freeze(n) # freezing `n` automatically freezes its adjoints too!
# nodeTags.set(frozenNode, list())       # compile-time error E0303: requires `mut` target
# nodeTags.get(frozenNode).add(9)        # compile-time error E0303: `get(frozenNode)` is `const borrowed`
assert(publicNodeTags.get(frozenNode).get(0) == 7)

# Safe to read across threads in `parallel (...)`:
def sums = parallel (
    def s1 = publicNodeTags.get(frozenNode).get(0)
    def s2 = publicNodeTags.get(frozenNode).get(1)
) then (s1 + s2)
assert(sums == 15)
```

---

## 3. Settled Design Decisions (`BIP097-D1`–`BIP097-D12`)

### 3.1 `BIP097-D1`: Target Eligibility & Strict Opacity (`BIP097-Q1`)

- **Eligible targets:** Only **top-level named Babble `class`es** (`ClassShape.Kind.CLASS`, declared at module top level or inside a module-level `static` block) may carry adjoints.
- **Excluded targets (rejected with `E0246`):**
  - `record` (`ClassShape.Kind.VALUE_CLASS`): preserves structural value equality (`==`/`hashCode`), `ScalarReplacePass` SROA unboxing (`$u0` bridges), `RecordReuse` (FBIP), and future Valhalla identity-less value classes (`BIP018-P4`, `BIP065-I3`).
  - `enum` (`ClassShape.Kind.ENUM`), `interface`, core scalars/collections/tuples/arrays/slices/tensors/flagsets, Java classes, and local/anonymous `class` expressions inside functions.
- **Strict opacity:** Adjoints are invisible to `Target` and to any module without the handle. They never participate in `obj.x` member resolution (`BIP002-D2`), `toString()`, `==` / `hashCode()`, `same(a, b)`, or `classof(obj)`.

### 3.2 `BIP097-D2`: Pure-`SLL` Surface Syntax, Handle Types, and Placement (`BIP097-Q13`)

- **Keyword budget:** Introduces exactly **one** new reserved keyword, `adjoint` (added to `TokenKind`, `docs/GRAMMAR.md`, `AstLexer`, and `babble-syntax`). Consistent with `BIP069-D10`, `adjoint` remains valid as a `memberName` after `.`/`?.`, in named arguments, and on member declarations, while bare local variable declarations named `adjoint` are rejected with `E0126`. Existing keywords `var` and `for` are reused.
- **Declaration expression (pure-`SLL`, `BIP015`, `BIP069`):**

```ebnf
adjointExpr ::= 'adjoint' 'var'? 'for' NL* adjointTarget NL* '(' NL* expr NL* ')'
adjointTarget ::= qualifiedIdent ('of' typeParams)?
```

- Bound via standard `def` / `export def` (matching `class`, `record`, `enum`, `interface`, and `type`):
  - Read-only (`def`) adjoint: `export def tag = adjoint for Point (fn (p) -> (p.x + p.y))`
  - Writable (`var`) adjoint: `export def cache = adjoint var for Node (fn (n) -> (list()))`
  - Parametric generic target: `export def meta of T = adjoint var for Box of T (fn (b) -> (list()))`
  - Zero-arg factory form: `export def mark = adjoint var for Node (fn () -> (0))`
- **Factory inference:** When the factory is a function literal `fn (p) -> (...)`, an unannotated parameter `p` is inferred as `const borrowed Target` (with `Target`'s type parameters bound from the enclosing `def ... of (...)` header). Any expression whose type is a callable accepting `(const borrowed Target)` or `()` and satisfying `BIP097-D5` is accepted.
- **Placement restriction:** An `adjointExpr` may appear **only** as the initializer of a module top-level `def` (with or without `export`) or a `static (...)` block `def`. Placing `adjoint` inside a function body, constructor body, loop, `if`/`match` branch, or expression sub-tree is rejected in `BlockScopes` with `E0107`. This guarantees every program registers a statically bounded number of adjoint slots per class per evaluation.
- **Handle type syntax (`TypeParser`, `TypeDisplay`, `docs/GRAMMAR.md`):**

```ebnf
adjointType ::= 'adjoint' 'var'? 'of' NL* '(' NL* type ',' NL* type ','? NL* ')'
```

- Lowercase parameterized core types matching `list of T`, `map of (K, V)`, `slice of T`, `tensor of (...)`, and `flagset of E`:
  - `adjoint of (Target, V)` — read-only adjoint handle.
  - `adjoint var of (Target, V)` — writable adjoint handle (`adjoint var of (Target, V) <: adjoint of (Target, V)`).
- Crucially, slot writability uses `var`—**never `mut`**—avoiding any syntactic or semantic collision with `BIP053`'s `capPrefix` (`mut T`), because `adj.set(obj, v)` mutates `obj`'s slot, not the immutable handle `adj`.

### 3.3 `BIP097-D3`: Hybrid Registration Lifecycle & Per-Evaluation Isolation (`BIP097-Q2`)

- **Static declaration:** Every `adjoint` declaration is visible to `BlockScopes`, `TypeChecker`, `EffectChecker`, `TypedModuleSummary`, and `babble-syntax` (`babble/types/` + `babble-lsp`), giving full static typing, effect checking, and cross-module type summaries.
- **Dynamic module-init registration (open-world):** At runtime, evaluating the `def` initializer in the declaring module registers the adjoint onto `Target`'s runtime `BabbleClass` (assigning a dense sequential `slotIndex` `0, 1, 2, ...`) and produces the immutable `AdjointHandle` value. This seamlessly supports:
  - Separate compilation (`babble-maven-plugin` library JARs loaded via `Launcher.open(...)` where upstream JARs are compiled before downstream libraries exist).
  - Interactive REPL (`BabbleSession`) inputs attaching new adjoints to classes defined in earlier inputs.
  - Dynamic `import(path)` modules.
- **Evaluation isolation:** Adjoint registrations live on the per-evaluation `BabbleClass` instance (or `ScriptRuntime`-scoped registry when a single JVM class is shared across multiple `BabbleScriptEngine.eval(...)` calls; see §6.4). Independent evaluations and concurrent JUnit tests never leak registrations across each other.
- **Closed-world AOT/WasmGC optimization:** In `babblec` AOT JVM and WebAssembly 3.0 builds (where `WasmProgramLinker` / `JvmAotCompiler` sees the complete closed module graph), static `adjoint` declarations on each class are collected at link time and flattened into direct fields with zero dynamic registry overhead (`BIP097-D11`).

### 3.4 `BIP097-D4`: Eager Construction + Atomic Lazy Backfill (`BIP097-Q3`, `BIP097-Q5`, `BIP097-Q8`)

- **Eager initialization after construction:** Whenever a `Target` instance is constructed, every adjoint already registered on `Target` runs eagerly **immediately after `Target`'s constructor body / `init` completes** (and strictly **once** at the outermost constructor exit, never twice on `BIP040` delegating `this(...)` constructors). Because `FieldInitAnalysis` (`BIP040`) guarantees all fields of `Target` are definitely initialized before the constructor exits, no factory ever observes a half-initialized `this`.
- **Factory input:** Each factory receives either `const borrowed Target` (reading any public member of the freshly initialized `Target`) or zero arguments `()`. Receiving `mut borrowed Target` is forbidden so third-party factories cannot silently mutate `Target` during construction.
- **Sentinel vs. `null`:** Because `V` may be nullable (`V?`), uninitialized slots are represented by a private runtime sentinel `UNINITIALIZED` (never `null`), ensuring a factory returning `null` is faithfully cached and never re-executed.
- **Lazy backfill for pre-existing instances:** Because any third-party module `B` importing `Target`'s module `A` initializes *after* `A`'s top-level statements (such as `static def EMPTY = Target()` or earlier REPL instances), calling `adj.get(obj)` on an instance whose `$adjoints` array is `null`, shorter than `slotIndex + 1`, or still holds `UNINITIALIZED` at `slotIndex` lazily runs `adj`'s factory once and installs the result.
  - Calling `adj.set(mutObj, v)` on a pre-existing instance before any `get` grows the slot array if needed and stores `v` directly, skipping the factory.
  - Calling `adj.replace(mutObj, v)` on a pre-existing instance before any `get` runs the factory first so the returned previous `unique V` is always initialized, then stores `v`.
- **Concurrent backfill on `const shared` pre-existing instances:** If two threads inside `parallel (...)` concurrently call `adj.get(Target.EMPTY)` on a pre-existing `const shared` instance, the slow path executes the `pure + nothrow + threadsafe + @TERMINATING` factory **outside any lock** and installs the result via atomic CAS (`UNINITIALIZED` → `val`, growing `$adjoints` via CAS copy-loop if needed). If a thread loses the CAS race, it discards its speculatively computed pure value and returns the single winning value stored in the slot—guaranteeing **zero deadlocks**, **zero torn state**, and **single-instance convergence**. Normal eagerly-initialized instances hit a lock-free O(1) array/field load.

### 3.5 `BIP097-D5`: Strictly `pure` + `nothrow` + `threadsafe` + `@TERMINATING` Factory Contract (`BIP097-Q6`)

Because an eager factory executes inside *every* `Target(...)` call—including upstream callers unaware of the adjoint, `pure`/`nothrow` functions, and `parallel (...)` branches—every adjoint factory must be statically verified to satisfy:

1. **Purity:** `@HERMETIC` and `@DETERMINISTIC` (no `io`, no `volatile`, no reads or writes of mutable shared/captured state; rejected with `E0301`/`E0302`/`E0304`).
2. **Non-throwing:** `@NOTHROW` (rejected with `E0307`; factories modeling fallibility or optionality return `V?` or a result value).
3. **Thread safety:** `@THREADSAFE` (all captured outer bindings must be `const shared` + `Sync`, matching `BIP043`).
4. **Termination:** `@TERMINATING` (verified by `SizeChangeTermination`, rejected with `E0308`).
5. **Non-mutating, non-escaping parameter:** Takes `const borrowed Target` (or `()`), so the factory cannot mutate `t` or retain an alias to `t` past construction.

**Consequences:**
- `Target(...)`'s own inferred purity, `nothrow`, `@THREADSAFE`, and `@TERMINATING` contracts remain 100% sound in open-world compilation without knowing what adjoints exist downstream.
- Non-escaping `class` allocations whose adjoints are never read remain 100% eligible for `ClassSroaHelper` scalar replacement and `HirDcePass` dead-allocation elimination (`BIP097-D11`).

### 3.6 `BIP097-D6`: Capability-Governed Access & `ModalKind.ALWAYS` (`BIP097-Q7`, `BIP097-Q9`)

Adjoint mutability and access are governed strictly by Babble's existing 2×3 reference capability grid (`BIP053`) and `def`/`var` distinction (`BIP034`):

- **`def` vs. `var` adjoints on `ModalKind.ALWAYS` classes:**
  - Today ([ModalKindTable.java](../../../babble-core/src/main/java/org/babblelang/analysis/types/ModalKindTable.java)), a `def`-only `class` (no `var` fields, no `mut` fields, no `mut` methods, no mutable captures) is `ModalKind.ALWAYS` (mode-crossing `const shared`, never held as `mut`).
  - **Read-only (`def`) adjoints** (`adjoint for Target (...)`) may attach to **any** eligible `class`, including `ModalKind.ALWAYS` classes.
  - **Writable (`var`) adjoints** (`adjoint var for Target (...)`) may attach **only** to non-`ModalKind.ALWAYS` (mutable) `class`es; attaching `adjoint var` to a deeply immutable `def`-only `class` is a compile-time error (`E0313`).
- **Viewpoint adaptation (`▷`) on `adj.get(obj)`:**
  - Exactly mirrors member field projection (`obj.f`) in `BIP044` / `BIP053`:
    - If `V` is deeply immutable (`ModalKindTable.isDeeplyImmutable(V)`), `adj.get(obj)` returns `const shared V` (freely escapable/storable regardless of `obj`'s capability).
    - Otherwise, on any `const` receiver (`const borrowed`, `const shared`, `const unique`), `adj.get(obj)` returns `const borrowed V`.
    - On any `mut` receiver (`mut borrowed`, `mut unique`, `mut shared`), `adj.get(obj)` returns `mut borrowed V`—even for a `def` adjoint (matching Babble's rule that a `def` field holding a `mut unique` container cannot be rebound, while its contents may be mutated through a `mut` receiver and become deeply read-only once `obj` is frozen).
- **Write gating on `adj.set(obj, v)` and `adj.replace(obj, v)`:**
  - Require a `mut` capability on `obj` (`mut borrowed`, `mut unique`, or `mut shared`); calling `set`/`replace` on a `const` `obj` is rejected with `E0303`.
  - Freezing `obj` (`freeze(obj)` → `const unique Target` → `const shared Target`) automatically freezes every adjoint slot on `obj` with zero runtime traversal.

### 3.7 `BIP097-D7`: Owned (`unique V`) / `const shared V` Storage & `freeze`/`Send`/`Sync` Soundness (`BIP097-Q10`)

When upstream Module A calls `freeze(obj)` (`AliasHeap.isDeeplyUnique(obj)`) or moves/shares `obj` across `parallel (...)` (`Send`/`Sync`), Module A does **not** know which third-party adjoints exist. Soundness in open-world compilation is guaranteed by two invariants enforced at every adjoint declaration and write site:

1. **Exclusive ownership or deep immutability of `V`:**
   - The factory's return capability and the `v` argument of `adj.set(obj, v)` / `adj.replace(obj, v)` must transfer either **`unique V`** (`mut unique V` or `const unique V`, moved into the slot) or **`const shared V`** (deeply immutable).
   - Storing a `mut shared V` or `borrowed V` is statically rejected (`E0304`/`E0312`).
   - *Soundness invariant:* Because every adjoint slot on `obj` is either exclusively owned by `obj` (`unique`, zero external `mut` aliases) or already deeply immutable (`const shared`), `AliasHeap.isDeeplyUnique(obj)` in Module A remains a sound sufficient condition for deep uniqueness of `obj`'s entire reachable heap graph, including all unknown third-party adjoints.
2. **`Send`/`Sync` preservation (`BIP043`):**
   - If `Target` is `Send` (evaluated parametrically in `ModalKindTable` under `Target`'s type parameters), then `V` **must** also satisfy `Send` (with the same type-parameter dependencies; rejected with `E0312` if not).
   - Because Babble derives `Sync` for `const shared` graphs from `Send` + deep immutability (`BIP043`, `BIP053`), preserving `Send` + exclusive ownership (`unique` / `const shared`) automatically preserves `Sync` on frozen `const shared Target` and on `ModalKind.ALWAYS` classes as well.
3. **`AliasHeap` & `BorrowLiveness` tracking:**
   - `adj.get(obj)` is modeled in `AliasHeap` as an attached synthetic field projection `FieldProj(objNode, "$adjoint:" + handleKey)` carrying `AliasHeap.ATTACHED_PROJECTION` (or `Region(objNode)` when `adj` is a dynamic first-class handle parameter).
   - Consequently, `BorrowLiveness` prevents mutating, moving, freezing, or aliasing `obj` while a `mut borrowed V` returned by `adj.get(obj)` is still live, and prevents freezing `obj` while an active borrow of an adjoint exists.

### 3.8 `BIP097-D8`: Typed Handle API & Capability Attenuation (`BIP097-Q4`, `BIP097-Q14`)

Every adjoint handle is itself deeply immutable (`ModalKind.ALWAYS`, `const shared`, `Send & Sync`), so handles may be stored in top-level `def`s, passed to helper functions, and captured freely inside `parallel (...)`.

|         Handle Type          |       Method       |           Receiver Capability Required           |                                                                                                  Signature & Semantics                                                                                                   |
|------------------------------|--------------------|--------------------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `adjoint of (Target, V)`     | `.get(obj)`        | `const borrowed Target` or `mut borrowed Target` | Returns viewpoint-adapted `borrowed V` (or `const shared V` if `V` mode-crosses). Triggers atomic lazy backfill if `obj` predates registration.                                                                          |
| `adjoint var of (Target, V)` | `.set(obj, v)`     | `mut borrowed Target`                            | Moves `unique V` (or `const shared V`) into `obj`'s slot; returns `void`. Skips factory on uninitialized pre-existing instances.                                                                                         |
| `adjoint var of (Target, V)` | `.replace(obj, v)` | `mut borrowed Target`                            | Moves `unique V` (or `const shared V`) into `obj`'s slot and returns the previous owned `unique V` (or `const shared V` if `V` mode-crosses). Initializes pre-existing `UNINITIALIZED` slot via factory before swapping. |
| `adjoint var of (Target, V)` | `.readOnly()`      | —                                                | Returns a distinct read-only `adjoint of (Target, V)` view sharing the same `slotIndex` with `writable = false`.                                                                                                         |

- **Subtyping & non-forgeability:** `adjoint var of (Target, V) <: adjoint of (Target, V)`. Calling `cache.readOnly()` allocates a tiny immutable read-only wrapper whose runtime `writable` flag is `false`, so downstream code holding `publicCache: adjoint of (Node, V)` **cannot** forge write access via a runtime `as adjoint var of (Node, V)` cast (`Types.check` rejects non-writable handles as `adjoint var`).

### 3.9 `BIP097-D9`: Parametric Generic Class Targets & Variance (`BIP097-Q12`)

- **Parametric attachment:** A generic top-level `class` `Box of (T, U)` may be targeted by a generic top-level adjoint `def`:

  ```babble
  export def cache of (T, U) = adjoint var for Box of (T, U) (fn (b) -> (...))
  ```

  - The target's type arguments must bind every type parameter of `Target` to a distinct type parameter declared on the `def` header (no concrete specialization like `for Box of int`, no repeated variable like `for Pair of (T, T)`, no partial application; rejected with `E0246`).
  - `V` may mention any subset of `(T, U)` (including none, e.g., attaching an `int` tag to any `Box of T`).
  - Type bounds on `T` declared on `Target` are inherited automatically; additional tighter bounds on `def meta of (T: Comparable)` that `Target` itself does not enforce are rejected (`E0246`) because the eager factory runs for *every* `Box of T` instantiation at runtime.
- **Erased runtime slot:** All instantiations of `Box of T` share one runtime `slotIndex` on `Box`'s class descriptor. Type safety follows from parametricity: the factory is type-checked parametrically in `T`, so it constructs a valid `V` for every possible `T`.
- **Use-site inference & variance (anti-heap-pollution):**
  - At call sites `cache.get(boxOfInt)`, `T` is inferred from `boxOfInt` (or passed explicitly as `(cache of int).get(boxOfInt)`).
  - For `set` and `replace`, `obj` must be `mut`, and `mut` generic instances are strictly **invariant** in Babble (`TypeVariance`), preventing `Box of Cat` from widening to `mut Box of Animal` and storing a `Dog` into a `Cat` box's adjoint.
  - For `get` on a `const` generic receiver where `Target` is covariant in `T`, `TypeChecker` checks that `V` is covariant in `T` at the widened read (or instantiates `T` invariantly when `V` is invariant/contravariant in `T`), matching `MemberTypes` field-read variance rules.

### 3.10 `BIP097-D10`: Cross-Adjoint Dependencies & Deterministic Cycle Detection (`BIP097-Q15`)

- **Order-independent cross-adjoint reads:** Inside `adjA`'s factory on instance `t`, calling `adjB.get(t)` (where `adjB` is another adjoint on `Target`) is permitted. If `adjB`'s slot on `t` is still `UNINITIALIZED`, `adjB.get(t)` initializes `adjB` on demand right away, and `initAll`'s outer loop skips `adjB` once it sees `slots[slotB] != UNINITIALIZED`. Thus cross-library adjoint composition never depends on module import or registration order.
- **Static cycle detection:** When direct static `adj.get(t)` edges between top-level adjoint factories on the same target class form a cycle (`A -> A` or `A -> B -> A`) within the analyzed module graph, `EffectChecker` rejects the cycle at compile time (`E0120`).
- **Runtime cycle backstop:** Indirect cycles (through first-class handle parameters or mutual module import cycles) are detected deterministically at runtime via a lightweight per-thread active-initialization stack of `(Object instance, int slotIndex)` pairs (zero allocation on the non-reentrant fast path; using `same` / reference identity on `instance`). Re-entering `(t, slotIndex)` on the **same thread** throws `BabbleException: Cyclic adjoint initialization: <adjointName>`, whereas a **different thread** concurrently backfilling `(t, slotIndex)` on a pre-existing `const shared` instance runs independently and reconciles via CAS (`BIP097-D4`)—never falsely reporting a cycle and never deadlocking.

### 3.11 `BIP097-D11`: Runtime Storage, Orthogonal `HIR`, and Multi-Backend Lowering (`BIP097-Q11`)

#### Orthogonal Core `HIR` (`BIP091`)

Following `BIP091-D1`, all adjoint operations lower to a single new sealed `HirIntrinsic` variant—zero additions to the `43` top-level `HirExpr` nodes and zero edits to generic HIR walkers (`forEachChild`, `mapChildren`, `withMeta`, `WasmProgramLinker` reachability scans, `HirLicmPass`, `HirVerifier`, or `WasmLinear*`):

```java
// Added to sealed interface HirIntrinsic (org.babblelang.ir.hir.HirIntrinsic)
record AdjointOp(
        AdjointOpKind kind,          // REGISTER, GET, SET, REPLACE, READ_ONLY
        String targetClassId,        // canonical ClassShape id of Target (or null for dynamic handle)
        String adjointName,          // diagnostic/display name
        boolean writable,            // true for `adjoint var`
        int closedWorldSlotIndex     // -1 in open-world; >= 0 when flattened by closed-world linker
) implements HirIntrinsic { ... }
```

- **`shallowEffect` (`BIP091-D3`):**
  - `READ_ONLY`: `isPureNothrowSelf() == true` (`IrEffect.PURE_NOTHROW`).
  - `REGISTER`: mutates target class registry (top-level init effect, non-droppable).
  - `GET`: reads `AliasClass` of `obj`'s adjoint slot (`mayThrow` only if runtime cycle is possible; pure + droppable when non-cyclic and result unused, enabling `ClassSroaHelper` & `HirDcePass` to eliminate dead local allocations).
  - `SET` / `REPLACE`: writes `AliasClass` of `obj`'s adjoint slot (non-droppable).
- **Optimizer (`ClassSroaHelper` / `ScalarReplacePass` / `HirDcePass`):**
  - Because every factory is `pure + nothrow + threadsafe + @TERMINATING` (`BIP097-D5`), a non-escaping local `class` instance whose adjoints are never read can be scalar-replaced or dead-code-eliminated without running eager factories—100% observationally equivalent.
  - Inside `literally (...)` (`BIP048`), barriers remain opaque and preserve exact `-O0` adjoint calls.

#### Open-World JVM & Interpreter Layout (`babble-runtime`, `babble-backend-jvm`, `babble-core`)

- **Runtime interface (`babble-runtime`, `java.base`-only):**
  - New `BabbleAdjointHost` sub-interface of `BabbleCompiledObject`, implemented **only** by compiled `ClassShape.Kind.CLASS` classes (never by `record`s or `enum`s):

    ```java
    public interface BabbleAdjointHost extends BabbleCompiledObject {
        Object[] $babble$adjoints();
        boolean $babble$casAdjoints(Object[] expected, Object[] updated);
    }
    ```
  - `ClassGen` emits one hidden field `private volatile Object[] $adjoints` (initially `null`) plus a single `VarHandle` CAS helper on `ClassShape.Kind.CLASS` classes, and emits `AdjointSupport.initAll(this, $babble$class$static)` (or the eval-scoped `BabbleClass`) at the end of the outermost constructor (`ClassGen` / `BabbleClass.construct`).
  - When `0` adjoints are registered on `Target`, `cls.adjointRegistry()` is `AdjointRegistry.EMPTY` (`length == 0`), `initAll` returns immediately, and `$adjoints` stays `null` (**zero extra heap allocation**).
  - `InterpretedInstance` carries the matching `volatile Object[] adjoints` field (allocated lazily only for `ClassShape.Kind.CLASS` when adjoints exist), sharing `AdjointSupport` and `AdjointHandle` directly with compiled JVM code so interpreted and compiled classes interoperate seamlessly.
- **Fast path vs. slow path:**
  - `AdjointHandle.get(obj)`: single volatile array load + bounds check + sentinel check (`val != UNINITIALIZED`), delegating only missing/uninitialized slots to `AdjointSupport.slowGet(...)`.
  - `AdjointHandle.set(obj, v)`: ensures `slots.length > slotIndex` (growing via CAS copy-loop if pre-existing) and writes `slots[slotIndex] = v` (`VarHandle.setRelease`).

#### Closed-World AOT Flattening (`babblec` JVM & WebAssembly 3.0)

In closed-world AOT builds (`JvmAotCompiler` when no dynamic `import(expr)` is present, and all `WasmAotCompiler` builds):

1. **Whole-program adjoint table collection:** `WasmProgramLinker` (and `JvmAotCompiler`) scans all reachable `HirIntrinsic.AdjointOp(REGISTER, ...)` declarations and builds the exact closed list of adjoints `A_0..A_{k-1}` per target `class`.
2. **Zero-adjoint fast path (`k == 0`):** Classes with `0` adjoints emit **no `$adjoints` field**, **no `BabbleAdjointHost` methods**, and **no `initAll` call**—preserving byte-identical `.wasm` and `.class` footprints for all existing programs!
3. **Direct-field flattening (`k > 0`):**
   - **WebAssembly 3.0 (`WasmGC`):** Target struct `$Class_T` appends `k` direct fields `$adj_0 .. $adj_{k-1}` (typed as `(mut (ref null $Any))` or unboxed primitive when proven strictly eager and acyclic with zero pre-init instances!). `AdjointOp(GET)` lowers directly to `struct.get $Class_T $adj_i` (with sentinel branch only if lazy-backfill or cross-adjoint re-entrancy is reachable); `AdjointOp(SET)` lowers directly to `struct.set $Class_T $adj_i`; `AdjointHandle` is a compact `$AdjointHandle` struct `(slotId: i32, writable: i32, getterFnRef, setterFnRef)` supporting first-class handle passing with direct devirtualization when the handle binding is statically known!
   - **JVM AOT:** Assigns static `closedWorldSlotIndex` (`0..k-1`), eliminates dynamic `AdjointRegistry` synchronization, and flattens known single-handle `get`/`set` into direct field reads/writes when no pre-existing backfill is possible.

### 3.12 `BIP097-D12`: Eleven-Engine Matrix, Diagnostics & Java Boundary (`BIP097-Q16`)

- **Engine parity (`BIP067`):** Implemented identically across `interpreter-java-jvm`, `compiler-jvm-o0`/`-o1`/`-o2`, `compiler-wasm-o0`/`-o1`/`-o2`, and `interpreter-babble-jvm-o2`/`interpreter-babble-wasm-o2` (`babblebabble`, plus `babble-syntax` parser/formatter/Hierarchy-1 type checker and `babble-lsp` hover/go-to-definition/completion from `BIP086`).
- **Lean 4 engines:** Deferred initially (`# skip lean: adjoints (BIP097)` on adjoint specs), with a clean path to mechanize the `freeze(obj)` + owned-adjoint deep-uniqueness proof in `formal/BabbleFormal/` under `BIP046` later.
- **Java interop boundary:** Adjoints are Babble-only—never exposed as public Java fields on compiled classes. Java consumers interact with adjoints via exported Babble functions or handles, preserving `babble-runtime`'s strict `java.base`-only boundary (`RuntimeBoundaryTestCase`).
- **Diagnostics (`BIP062`):** Reuses existing codes (`E0107`, `E0120`, `E0126`, `E0201`, `E0205`, `E0301`, `E0302`, `E0303`, `E0304`, `E0307`, `E0308`, `E0312`, `E0313`) and adds one new code `E0246` (*Invalid adjoint declaration or target*, covering non-`class` targets, specialized generic targets like `Box of int`, extra type-parameter bounds, and invalid factory signatures) with doctested `--explain E0246` documentation.

---

## 4. Settled Questions

|   Question   |   Decision   |                                                                                             Resolution                                                                                             |
|--------------|--------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `BIP097-Q1`  | `BIP097-D1`  | Babble top-level named `class`es only (identity types); `record`s stay pure value types (SROA/Valhalla-clean).                                                                                     |
| `BIP097-Q2`  | `BIP097-D3`  | Hybrid: static declaration for typing/effects + dynamic module-init registration (closed-world AOT/WasmGC flattens).                                                                               |
| `BIP097-Q3`  | `BIP097-D4`  | Eager initialization at `Target` construction time (after constructor completes).                                                                                                                  |
| `BIP097-Q4`  | `BIP097-D8`  | Capability-based typed handle (`adj.get(obj)`, `adj.set(obj, v)`, `adj.replace(obj, v)`, `adj.readOnly()`).                                                                                        |
| `BIP097-Q5`  | `BIP097-D4`  | Eager for newly constructed instances + atomic CAS lazy backfill for pre-existing instances (`Target.EMPTY`, REPL).                                                                                |
| `BIP097-Q6`  | `BIP097-D5`  | Factory must be strictly `pure` + `nothrow` + `threadsafe` + `@TERMINATING`.                                                                                                                       |
| `BIP097-Q7`  | `BIP097-D6`  | Governed by `obj`'s capability (`set`/`replace` require `mut obj`; `get` applies viewpoint adaptation `▷`; `freeze(obj)` freezes adjoints).                                                        |
| `BIP097-Q8`  | `BIP097-D4`  | Factory runs after `Target`'s outermost constructor finishes, taking `const borrowed Target` (or 0-arg `()`).                                                                                      |
| `BIP097-Q9`  | `BIP097-D6`  | Both `def` (read-only) and `var` (settable) adjoints; `def`-only immutable classes (`ModalKind.ALWAYS`) accept only `def` adjoints.                                                                |
| `BIP097-Q10` | `BIP097-D7`  | Stored `V` must be exclusively owned (`unique V` moved in) or deeply immutable (`const shared V`), plus `Send` whenever `Target` is `Send`.                                                        |
| `BIP097-Q11` | `BIP097-D11` | Embedded nullable `$adjoints` slot array on open-world `class` instances (`null` when 0 adjoints) + closed-world AOT/WasmGC direct-field flattening, unified under `HirIntrinsic.AdjointOp`.       |
| `BIP097-Q12` | `BIP097-D9`  | Parametric adjoints over all type parameters of generic classes (`for Box of T`, `V` may depend on `T`); runtime-unsound specializations (`for Box of int`) and tighter extra bounds rejected.     |
| `BIP097-Q13` | `BIP097-D2`  | `def`-bound `adjoint [var] for Target (factory)` expression and `adjoint [var] of (Target, V)` core handle types, pure-`SLL` with only one new keyword (`adjoint`), top-level/`static` only.       |
| `BIP097-Q14` | `BIP097-D8`  | Full handle API (`get`, `set`, `replace`, `readOnly`) with non-forgeable read-only wrapper and `adjoint var of (Target, V) <: adjoint of (Target, V)` subtyping.                                   |
| `BIP097-Q15` | `BIP097-D10` | Order-independent cross-adjoint reads inside factories via on-demand initialization, with static direct-cycle rejection (`E0120`) and deterministic per-thread runtime cycle detection.            |
| `BIP097-Q16` | `BIP097-D12` | Full parity across Interpreter, JVM (`-O0`/`-O1`/`-O2`), WebAssembly 3.0 (`-O0`/`-O1`/`-O2`), `babblebabble`, and `babble-lsp`; Lean 4 deferred (`# skip lean`); Babble-only at the Java boundary. |

---

## 5. Architecture & Runtime Flow

### 5.1 Compiler & Runtime Pipeline

```mermaid
flowchart TB
    SRC["Babble Source\nexport def cache = adjoint var for Box of T (fn (b) -> (...))"] --> PARSE["AstLexer / AstParser + TypeParser (BIP015)\n& babble-syntax (BIP086)"]
    PARSE --> FE["Front-End Analysis\n• BlockScopes: top-level/static placement (E0107)\n• TypeChecker: target class, parametric T, variance (E0246)\n• EffectChecker: pure+nothrow+threadsafe+@TERMINATING\n• ModalKindTable: ALWAYS & Send checks\n• AliasHeap + BorrowLiveness: unique/shared store, FieldProj borrow\n• Static direct-cycle check (E0120)"]
    FE --> TT["AST-Free TypedTree & TypedModuleSummary (BIP053)"]
    FE --> INT["Interpreter\n(InterpretedInstance.$adjoints + AdjointSupport)"]
    TT --> HIR["Orthogonal Core HIR (BIP091)\nHirExpr.Intrinsic(HirIntrinsic.AdjointOp)"]
    HIR --> OPT["Optimizer (-O1 / -O2)\nClassSroaHelper + HirDcePass (dead-alloc safe)\nHirEffectAnalysis (alias-aware slot traits)"]
    OPT --> JVM_OPEN["Open-World JVM (ClassGen)\nBabbleAdjointHost + volatile $adjoints\n+ AdjointSupport.initAll"]
    OPT --> AOT["Closed-World AOT (babblec JVM & WasmProgramLinker)\n0 adjoints -> 0 fields, 0 overhead\nk > 0 adjoints -> flattened direct fields ($adj_0..k-1)"]
```

### 5.2 Slot Lifecycle & Concurrent Backfill State Machine

```mermaid
stateDiagram-v2
    [*] --> Unregistered: Instance created before module B loads (e.g. Target.EMPTY)
    [*] --> EagerInit: Instance created after module B loads (outmost ctor exit)

    EagerInit --> Initializing: initAll sets per-thread (obj, slot) guard
    Unregistered --> Initializing: slowGet / replace grows $adjoints via CAS + per-thread guard
    Unregistered --> Populated: set(mutObj, v) grows $adjoints via CAS & stores v (skips factory)

    Initializing --> CycleError: Same thread re-enters (obj, slot) -> BabbleException
    Initializing --> Populated: Factory returns V -> CAS(UNINITIALIZED -> V); CAS loser returns winner

    Populated --> Populated: get(obj) -> lock-free O(1) load
    Populated --> Populated: set / replace on mut obj -> store new unique/shared V
```

---

## 6. Detailed Semantics & Edge Cases

### 6.1 Capability Viewpoint-Adaptation Matrix

| Receiver `obj` Capability | `adj.get(obj)` (`V` mutable) | `adj.get(obj)` (`V` deeply immutable) |   `adj.set(obj, v)` (`var` adjoint)    |   `adj.replace(obj, v)` (`var` adjoint)    |
|---------------------------|------------------------------|---------------------------------------|----------------------------------------|--------------------------------------------|
| `const borrowed Target`   | `const borrowed V`           | `const shared V`                      | `E0303` (error)                        | `E0303` (error)                            |
| `const shared Target`     | `const borrowed V`           | `const shared V`                      | `E0303` (error)                        | `E0303` (error)                            |
| `const unique Target`     | `const borrowed V`           | `const shared V`                      | `E0303` (error)                        | `E0303` (error)                            |
| `mut borrowed Target`     | `mut borrowed V`             | `const shared V`                      | Allowed (`unique` or `const shared V`) | Allowed → `unique V` (or `const shared V`) |
| `mut unique Target`       | `mut borrowed V`             | `const shared V`                      | Allowed (`unique` or `const shared V`) | Allowed → `unique V` (or `const shared V`) |
| `mut shared Target`       | `mut borrowed V`             | `const shared V`                      | Allowed (`unique` or `const shared V`) | Allowed → `unique V` (or `const shared V`) |

On a read-only (`def`) adjoint `adjoint of (Target, V)`, `.set` and `.replace` are absent (`E0210` / `E0213`). Calling `adj.get(mutObj)` on a `def` adjoint holding a `mut unique V` still returns `mut borrowed V` (allowing in-place mutation of `V`'s internals, matching Babble `def` fields), while rebinding the slot is forbidden.

### 6.2 `ModalKind` & `Send`/`Sync` Matrix

|                        Target Class Kind                         |               Allowed Adjoint Kind               |                                  Required `V` Traits                                  |                                                            Resulting `Target` Soundness                                                             |
|------------------------------------------------------------------|--------------------------------------------------|---------------------------------------------------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------|
| `def`-only `class` (`ModalKind.ALWAYS`, `Send & Sync`)           | `adjoint` (`def`) only (`adjoint var` → `E0313`) | `unique V` or `const shared V`, and `V: Send`                                         | Stays `ModalKind.ALWAYS` (`const shared`, `Send & Sync`); `get` only ever sees `const` receiver, so `V` is deeply frozen immediately upon creation. |
| Mutable `class`, `Send` (fields all `Send`)                      | `adjoint` (`def`) or `adjoint var`               | `unique V` or `const shared V`, and `V: Send`                                         | `mut unique Target` stays `Send`; `freeze(obj)` stays deeply unique & `Sync`.                                                                       |
| Mutable `class`, non-`Send` (e.g., holds non-`Send` Java handle) | `adjoint` (`def`) or `adjoint var`               | `unique V` or `const shared V` (`Send` not required)                                  | `freeze(obj)` stays deeply unique; `Target` remains non-`Send`.                                                                                     |
| Generic `class Box of T` (`Send` depending on `T`)               | `adjoint` (`def`) or `adjoint var` (if mutable)  | `unique V` or `const shared V`, and `ModalKind.sendDeps(V) ⊆ ModalKind.sendDeps(Box)` | Preserves parametric `Send`/`Sync` derivation for every instantiation `Box of ConcreteT`.                                                           |

### 6.3 Constructor Delegation (`BIP040`)

When a `class` defines multiple `init` constructors with `this(...)` delegation (`BIP040`), `AdjointSupport.initAll` runs **strictly once** when the outermost constructor finishes—never at the end of an inner delegated `init`. In `ClassGen` and `WasmConstructorEmitter`, delegating constructors pass through a private internal constructor entry (or omit `initAll` on the delegated target) so `initAll` executes only on the public construction path after all field initializations and post-delegation statements complete.

### 6.4 Multi-Evaluation Isolation, REPL (`BabbleSession`), and Separate Compilation

- **Per-evaluation `BabbleClass` registry:** Because `BabbleScriptEngine` caches compiled bytecode across multiple `eval(...)` calls while instantiating a fresh `BabbleClass` per evaluation (with `$babble$class$static` holding only the latest evaluation for single-eval fast paths, `BIP065`), `AdjointRegistry` lives on `BabbleClass` (not on a global JVM `Class<?>` static map). `DirectNew` passes the active evaluation's `BabbleClass` (via `$babble$class$static` in single-eval AOT, or `ScriptRuntime`/closure `BabbleClass` in multi-eval scripts), ensuring complete isolation between concurrent evaluations and REPL sessions.
- **REPL (`BabbleSession`):** A later REPL input declaring `def tag = adjoint for Point (...)` registers on the session's existing `Point` `BabbleClass`. Any `Point` instances created in earlier REPL inputs backfill lazily on first `tag.get(p)`, while new `Point(...)` instances run `tag`'s factory eagerly.
- **Separate Maven builds (`babble-maven-plugin`):** Library A compiled with `babble:compile` emits open-world `BabbleAdjointHost` hooks on its `class`es (`0` allocation when unused). Downstream Library B imports Library A's `TypedModuleSummary`, declares adjoints on A's classes, and registers them when Library B's module initializes under `Launcher.open(...)`—requiring zero recompilation of Library A.

---

## 7. Planned Implementation Phases (`BIP097-P1`–`BIP097-P5`)

```mermaid
flowchart LR
    P1["P1: Syntax, AST, babble-syntax\n& Front-End Typing\n(D1, D2, D8, D9)"] --> P2["P2: Effects, AliasHeap, ModalKind\n& Static Cycle Detection\n(D5, D6, D7, D10)"]
    P2 --> P3["P3: babble-runtime, Interpreter,\nHIR AdjointOp & Open-World JVM\n(D3, D4, D10, D11)"]
    P3 --> P4["P4: Closed-World AOT Flattening\n(JVM + Wasm 3.0) & SROA/DCE\n(D11)"]
    P4 --> P5["P5: babblebabble, babble-lsp,\nBIP032 Soundness & CI Gate\n(D12)"]
```

- **`BIP097-P1` — Grammar, AST, `babble-syntax` & Front-End Typing (`BIP097-D1`, `BIP097-D2`, `BIP097-D8`, `BIP097-D9`):**
  - Add `ADJOINT` token to `TokenKind`, `AstLexer`, `AstParser` (`adjointExpr`), `TypeParser` (`adjointType`), `org.babblelang.ast` sealed records, `docs/GRAMMAR.md`, and mirror in `babble-syntax` (`babble/syntax/` parser + `babble/format/` formatter + `babble/types/` Hierarchy-1 type checker).
  - Add `Type.Adjoint(Type.Instance target, Type value, boolean writable)` to `org.babblelang.analysis.model.Type` (and `TypeDisplay`, `TypeWalk`, `TypeAlgebra` subtyping `adjoint var <: adjoint`, and `TypedModuleSummary` cross-module serialization).
  - Enforce placement (`E0107`), `class`-only targets, parametric generic targets without specialization or extra bounds (`E0246`), factory signature/parameter inference, and `get`/`set`/`replace`/`readOnly` member typing and generic variance in `TypeChecker` + `TypedTreeEmitter`.
  - Register `E0246` in `DiagnosticCode` with `--explain E0246` documentation and doctests.
- **`BIP097-P2` — Effect Checker, `AliasHeap`/`BorrowLiveness`, `ModalKindTable` & Static Cycles (`BIP097-D5`, `BIP097-D6`, `BIP097-D7`, `BIP097-D10`):**
  - Enforce strictly `pure` + `nothrow` + `threadsafe` + `@TERMINATING` on adjoint factories in `EffectChecker` (`E0301`/`E0302`/`E0304`/`E0307`/`E0308`).
  - Enforce `ModalKind.ALWAYS` (`def`-only classes reject `adjoint var` with `E0313`), owned `unique V` / `const shared V` storage (`E0304`/`E0312`), and `V: Send` when `Target: Send` (`E0312`, parametric in `ModalKindTable`).
  - Model `adj.get(obj)` as an attached `AliasHeap.FieldProj` with viewpoint adaptation `▷` and `BorrowLiveness` conflict checking; enforce `mut` receiver on `set`/`replace` (`E0303`).
  - Add direct static adjoint-factory dependency cycle detection (`E0120`).
- **`BIP097-P3` — Runtime, `Interpreter`, Orthogonal `HIR` & Open-World JVM (`BIP097-D3`, `BIP097-D4`, `BIP097-D10`, `BIP097-D11`):**
  - Add `BabbleAdjointHost`, `AdjointRegistry`, `AdjointHandle` (with non-downcastable `readOnly()` view), and `AdjointSupport` (`initAll`, lock-free `get`, CAS-backed `slowGet`/`set`/`replace`, per-thread cycle stack) in `babble-runtime` (`java.base`-only).
  - Wire `InterpretedInstance` and `Interpreter` (`AdjointExpr`, `AdjointHandle` member calls, outermost-constructor `initAll`).
  - Add `HirIntrinsic.AdjointOp` to `org.babblelang.ir.hir.HirIntrinsic` (with `shallowEffect`, `HirFormatEngine` canonical printing, and `HirVerifier` checks) and lower from `TypedTree` in `HirBuilder`.
  - Emit `$adjoints` + `BabbleAdjointHost` + outermost-constructor `initAll` in `ClassGen` (only on `ClassShape.Kind.CLASS`, never on `record`/`enum`) and lower `HirIntrinsic.AdjointOp` in `HirEmitter` + `Types.check` for `adjoint` / `adjoint var` runtime casts.
- **`BIP097-P4` — Closed-World AOT Flattening (JVM & WebAssembly 3.0) & Optimizer Integration (`BIP097-D11`):**
  - Implement closed-world adjoint collection and direct-field flattening in `WasmProgramLinker` and `WasmClassEmitter` (`0` adjoints → `0` struct fields / byte-identical `.wasm`; `k > 0` adjoints → direct `$adj_0..k-1` fields + `$AdjointHandle` + per-slot cycle guard), and matching closed-world AOT slot specialization in `JvmAotCompiler`.
  - Verify `ClassSroaHelper` (`ScalarReplacePass`) and `HirDcePass` safely scalar-replace/eliminate non-escaping local `class` instances whose adjoints are never read, while preserving `literally (...)` (`BIP048`) barriers.
  - Add canonical `hir` and `.wat` golden specs under `babble-tests/src/test/batest/compiler/adjoints.batest.md`.
- **`BIP097-P5` — `babblebabble` & `babble-lsp` Parity, `BIP032` Soundness Round & Verification (`BIP097-D12`):**
  - Implement adjoint evaluation, registration, eager init, lazy backfill, and cycle detection in `examples/babblebabble/` (maintaining `WASM_BARE` cleanliness and Level-2 self-hosting).
  - Add hover, go-to-definition, and completion support for `adjoint` declarations and handle methods in `babble-lsp` (`BIP086`).
  - Run a preemptive `BIP032` adversarial soundness round via `-crib` across `interpret`, `-O0`, `-O1`, `-O2`, Wasm 3.0, and `babblebabble`, land all positive and negative `.batest.md` specs (`>= 90%` line/branch coverage across touched scopes), update `README.md`, `docs/ARCHITECTURE.md`, `docs/GRAMMAR.md`, and `BIP044`, and verify the full CI gate (`BIP067`).

---

## 8. Verification & Adversarial `BIP032` Soundness Plan

Every phase is validated through `-crib` (`BIP041`) and the multi-engine CI matrix (`BIP067`), with explicit `# skip lean: adjoints (BIP097)` until `BIP046` mechanization:

1. **Positive functional suites (`babble-tests/src/test/batest/adjoints/`):**
   - `adjoints_basic.batest.md`: `def` and `var` adjoints, 1-arg and 0-arg factories, nullable `V?` values (confirming `null` return is cached, not re-run), opacity (`toString`, `==`, `same`, `classof`, `obj.x`), multiple independent modules attaching adjoints to the same class, and `BIP040` delegating `init` constructors running factories strictly once.
   - `adjoints_generics.batest.md`: parametric `Box of T` adjoints, `V` depending on `T` and independent of `T`, cross-module imports, and first-class handle passing.
   - `adjoints_lifecycle.batest.md`: pre-existing `static` singletons (`Target.EMPTY`) lazy backfill, `set`-before-`get` skipping the factory, `replace`-before-`get` initializing the previous value, order-independent cross-adjoint reads during construction, and `parallel (...)` concurrent backfill convergence on a shared pre-existing instance.
   - `adjoints_capabilities.batest.md`: `unique V` in-place mutation through `mut` receiver, `replace` ownership transfer without losing uniqueness, `freeze(obj)` freezing adjoints, `readOnly()` attenuation, and `parallel (...)` concurrent reads of frozen adjoints.
   - `compiler/adjoints.batest.md`: canonical `hir` and `.wat` goldens verifying zero-field overhead on non-adjoint classes, direct WasmGC field flattening, and `ClassSroaHelper` dead-allocation elision.
2. **Adversarial `BIP032` soundness suite (`babble-tests/src/test/batest/soundness/adjoints_soundness.batest.md`):**
   - Attempting to smuggle a `mut shared` alias into a `Target` via an adjoint and then `freeze(obj)` (must fail statically with `E0304`/`E0312`).
   - Attempting to forge write access from `cache.readOnly()` via `as adjoint var of (Node, list of int)` (must fail at runtime with `Types.check` cast error).
   - Attempting heap pollution on covariant generic `Box of Cat` widened to `Box of Animal` (must fail statically on `set`/`replace` or invariant `V`).
   - Attempting to attach `adjoint var` to a `def`-only `ModalKind.ALWAYS` class (`E0313`), attach a non-`Send` adjoint to a `Send` class (`E0312`), or attach an `io`/`volatile`/throwing/non-terminating factory (`E0301`/`E0302`/`E0307`/`E0308`).
   - Attempting to mutate or move `obj` while a `mut borrowed V` from `adj.get(obj)` is still live (`E0306` `BorrowLiveness`).
   - Direct static adjoint cycles (`E0120`) and indirect first-class handle cycles (`BabbleException: Cyclic adjoint initialization`), plus stress-testing concurrent `parallel (...)` lazy backfill with zero false cycle errors and zero races.
3. **Unit & boundary suites:**
   - `RuntimeBoundaryTestCase` (`babble-runtime` stays `java.base`-only), `ArchitectureBoundaryTestCase`, `BabbleSession` REPL re-extension tests, multi-eval isolation tests (confirming two `BabbleScriptEngine.eval` calls never share adjoint slots), and `DiagnosticExplainTestCase` doctest for `E0246`.
