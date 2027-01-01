# BIP044: Babble Hierarchies — Data Types, Reference Capabilities, and Function Effects

|                 |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                            |
|-----------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**         | 044                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                        |
| **Date**        | 2026-11-28 (updated 2026-12-14 for `BIP047-I6`–`I7`, `BIP053-I1`–`I3`, `BIP055`, `BIP056`, `BIP059`, `BIP043`, `BIP066`, and `BIP069`)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                     |
| **Status**      | Active (Reference — informational conceptual & terminology specification; no code changes)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                 |
| **Synthesizes** | Object model ([bip002_object-model.md](../04-implemented/bip002_object-model.md)), function effects & ownership ([bip007_effects.md](../06-archived/bip007_effects.md)), static typing ([bip008_static-typing.md](../04-implemented/bip008_static-typing.md)), core types & variance ([bip011_core-types.md](../04-implemented/bip011_core-types.md)), HIR optimizations ([bip014_optimization-passes.md](../06-archived/bip014_optimization-passes.md)), pure-by-default effects & return-through-borrow ([bip016_consolidating-effect-annotations.md](../06-archived/bip016_consolidating-effect-annotations.md)), higher-order effect forwarding ([bip017_higher-order-function-effects.md](../04-implemented/bip017_higher-order-function-effects.md)), axioms & bytecode analysis ([bip019_refactoring-axioms.md](../04-implemented/bip019_refactoring-axioms.md), [bip030_axiom-nullability-and-inferred-effects.md](../04-implemented/bip030_axiom-nullability-and-inferred-effects.md)), arrays, arguments, intersections & type aliases ([bip020_array-types.md](../04-implemented/bip020_array-types.md), [bip021_optional-variadic-overloaded-arguments.md](../04-implemented/bip021_optional-variadic-overloaded-arguments.md), [bip022_intersection-types.md](../04-implemented/bip022_intersection-types.md), [bip023_type-aliases.md](../04-implemented/bip023_type-aliases.md)), tail calls & `forever` ([bip024_tail-calls.md](../04-implemented/bip024_tail-calls.md)), modular analysis & mode crossing ([bip027_tackling-complexity-in-the-compiler.md](../06-archived/bip027_tackling-complexity-in-the-compiler.md)), exceptions ([bip028_exception-handling.md](../04-implemented/bip028_exception-handling.md)), ranges ([bip031_ranges.md](../04-implemented/bip031_ranges.md)), immutable `def` & mutable `var` ([bip034_immutable-def-and-mutable-var.md](../04-implemented/bip034_immutable-def-and-mutable-var.md)), pattern matching ([bip038_pattern-matching.md](../04-implemented/bip038_pattern-matching.md)), `init` constructors ([bip040_constructors.md](../04-implemented/bip040_constructors.md)), E-graph pipeline rewrites ([bip042_egraph-pipeline-rewrites.md](../04-implemented/bip042_egraph-pipeline-rewrites.md)), verified structured parallelism ([bip043_parallelism.md](../04-implemented/bip043_parallelism.md)), scalar bounds & bounded scalar types ([bip047_scalar-bounds.md](../04-implemented/bip047_scalar-bounds.md)), `literally (...)` ([bip048_literally-optimization-guard.md](../04-implemented/bip048_literally-optimization-guard.md)), standard library & bitwise ops ([bip051_standard-library.md](../04-implemented/bip051_standard-library.md)), unified `CallContract` ([bip052_unified-call-contract-and-effect-checker.md](../04-implemented/bip052_unified-call-contract-and-effect-checker.md)), 2×3 reference capabilities, `AliasHeap` & canonical `TypedTree` ([bip053_unified-capabilities-alias-heap-and-typed-tree.md](../04-implemented/bip053_unified-capabilities-alias-heap-and-typed-tree.md)), enumerations ([bip056_enums.md](../04-implemented/bip056_enums.md)), tuples & variadic type packs ([bip059_tuples-and-variadic-type-packs.md](../04-implemented/bip059_tuples-and-variadic-type-packs.md)), and static bug & hygiene checks ([bip066_static-bug-and-hygiene-checks.md](../04-implemented/bip066_static-bug-and-hygiene-checks.md)) |
| **Scope**       | Authoritative terminology, subtyping & variance rules, Layer 1 vs. Layer 2 mapping, cross-hierarchy bridges, conceptual seams, and placement guidelines unifying Babble's three static hierarchies — **Data Types**, **Reference Capabilities**, and **Function Effects** — across the implemented language (§2–§6) and its `BIP043` verified structured parallelism extension (§7, implemented and mechanized in Lean 4 via `BIP046-I4` and Featherweight Babble)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |

---

## 1. Executive Summary

Babble's static semantics evolved across more than twenty focused proposals. Read individually, each proposal is crisp; read together, readers and contributors often ask how `class`/`record`/`enum`/`tuple`/`interface`, `def`/`var`, `const`/`mut`/`unique`/`borrowed`/`shared`, `Send`/`Sync`/`threadsafe`, and `io`/`volatile`/`nothrow`/`associative`/`calling` fit into one coherent picture.

This document establishes **one unified mental model and canonical vocabulary**:

> **Every static judgment in Babble sits in a 3-axis coordinate system:**
> $$\bigl(\,\textbf{Data Type},\;\; \textbf{Reference Capability},\;\; \textbf{Function Effect}\,\bigr)$$

1. **Hierarchy 1 — Data Types (`Type`):** *"What shape, operations, and intrinsic value invariants does this value carry?"*
2. **Hierarchy 2 — Reference Capabilities (`Capability` + `AliasHeap` + `BorrowLiveness`):** *"Who owns this reference, may it escape this call frame, and may this reference mutate through it?"*
3. **Hierarchy 3 — Function Effects & Algebraic Laws (`EffectSet` + `Purity` + `CallContract`):** *"What observable impact does calling this function have on the world, and what mathematical laws does it obey?"*

All three hierarchies share one core ergonomic principle from `BIP016` and `BIP053`: **Layer 1 (compiler lattices)** tracks fine-grained, orthogonal internal facts (`@HERMETIC`, `@DETERMINISTIC`, `@NOTHROW`, `@TERMINATING`, `@THREADSAFE`, the 6-cell `Capability` enum, `Purity`, `AliasHeap`, `BorrowLiveness`, `ModalKindTable`, `CallContract`), while **Layer 2 (surface syntax)** defaults to the safest common case (`const` everywhere; `borrowed` in parameters, returns, and annotated locals; `shared` in stored heap positions; pure-by-default & `threadsafe` functions) and requires keywords only to opt out (`io`, `volatile`, `mut`, `shared`) or request stronger guarantees (`unique`, `nothrow`, `threadsafe` on `io`/`volatile`/`mut`, algebraic traits) — while also accepting explicit `const` and `borrowed` so every cell of the grid is writable and every diagnostic prints valid Babble.

```mermaid
flowchart TB
    subgraph H1["1. Data Types — 'What shape & intrinsic invariants?'"]
        direction TB
        T_TOP["any? >: any (single unified bounded lattice)"]
        T_UNI["Unions (A | B) and Nullables (T? = T | null)"]
        T_INT["Interfaces (incl. Send, Sync) and Intersections (A & B)"]
        T_CONC["Concrete: scalars, record, class, object, enum, tuple, array, range, list/map/set, fn, Java classes"]
        T_BOT["nothing"]
        T_BOT --> T_CONC --> T_INT --> T_UNI --> T_TOP
    end

    subgraph H2["2. Reference Capabilities — 'Who owns it, may it escape, may it mutate?'"]
        direction TB
        R_GRID["2x3 Capability grid: {const, mut} x {unique, borrowed, shared}\nOwnership order: unique <= shared <= borrowed"]
        R_REL["Transfer (=>) at binding points (mut shared => const shared is FORBIDDEN)\nView (<=:) under constructors | Viewpoint adaptation (▷) on reads"]
        R_HEAP["AliasHeap (UNIQUE > LOCAL_FRESH > SHARED, strong updates, recency)\n+ BorrowLiveness (NLL-style borrow conflict check)"]
        R_GRID --- R_REL --- R_HEAP
    end

    subgraph H3["3. Function Effects — 'What does calling it do & what laws hold?'"]
        direction TB
        E_PUR["OPAL 5-point Purity ladder (covariant):\nnothrow <: pure-by-default <: volatile <: io (+ @TERMINATING, @THREADSAFE)"]
        E_ALG["Algebraic laws (covariant, orthogonal):\nidempotent, commutative, associative, monotone, injective"]
        E_HOF["Higher-order forwarding (BIP017): fn calling f\nUnified CallContract + CallTransfer (BIP052)"]
    end

    T_CONC -.->|"ModalKindTable mode crossing:\ndeeply immutable types collapse all 6 cells"| R_GRID
    R_GRID -.->|"const borrowed unlocks read-only\ngeneric covariance (TypeVariance)"| T_CONC
    R_HEAP -->|"mut unique / LOCAL_FRESH + hermetic mut\nallowed inside pure fn"| E_PUR
    H2 -->|"attached orthogonally to every slot"| FN["Type.Function\n(params + this + return + EffectSet)"]
    H3 -->|"attached to callable"| FN
    FN -.-> T_CONC
```

> **Reading guide:** Sections **§2–§7** describe **today's implemented Babble semantics**, grounded directly in the compiler's source files — incorporating [`BIP052`](../04-implemented/bip052_unified-call-contract-and-effect-checker.md) (unified `CallContract`, `SlotMode`, `CallTransfer`/`CallbackTransfer`, `CaptureInfo`, `EffectFlowState`/`EffectEscapeRules`), [`BIP053-I1`–`I3`](../04-implemented/bip053_unified-capabilities-alias-heap-and-typed-tree.md) (canonical AST-free `TypedTree`, finite-height `AliasHeap` + `BorrowLiveness`, and the unified 2×3 `Capability` grid that retired `frozen T`, `Bridge 3`, and `readOnlyNarrowedKeys`), [`BIP056`](../04-implemented/bip056_enums.md) (closed nominal `enum`s), [`BIP059`](../04-implemented/bip059_tuples-and-variadic-type-packs.md) (structural `tuple of (...)` and capability-free `Args...` variadic type packs), and [`BIP043`](../04-implemented/bip043_parallelism.md) (§7: verified structured parallelism — `Send`/`Sync`, `@THREADSAFE`, `parallel (...)`, and `std/parallel` — extending the exact same three hierarchies without adding a fourth, mechanized in Lean 4 under `formal/` via [`BIP046-I4`](../04-implemented/bip046_formal-verification-strategies.md)). See also [BIP054](../03-in-progress/bip054_java-interop-on-a-sound-core.md) for the planned Java-interop contract boundary.

---

## 2. Canonical Terminology & Layer 1 vs. Layer 2 Vocabulary

### 2.1 Canonical Glossary

Earlier BIPs used slightly different names for overlapping concepts ("ownership modifiers" in `BIP007`, "slot modifiers" in `BIP016`, "modal axes" in `BIP027`). `BIP044` standardizes the following terms across documentation and diagnostics:

|      Canonical Term      |                                                                                                                                                                                                                                                                                                       Definition                                                                                                                                                                                                                                                                                                        |                                                              Distinct From                                                               |
|--------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------|
| **Data Type**            | Pure, capability-free static classification of a value's shape, members, and intrinsic value invariants (`int`, `Vec3`, `Hittable & Describable`, `list of int`, `fn (...): R`). Represented by `org.babblelang.analysis.model.Type` (`BIP053-D14`).                                                                                                                                                                                                                                                                                                                                                                    | Reference capabilities (`const`, `mut`, `unique`, `borrowed`, `shared`) and function effects (`io`, `volatile`).                         |
| **Value Kind**           | How a data type is declared or backed: core scalar (`byte`..`string`), `null`, `record`, `class`, `object`, `enum` (symbolic and `enum of T`), `interface`, core collection (`list`..`entry`), `array of (T, dims...)` and its views `slice of (T, dims...)` (any rank, one axis by default; [BIP108](../04-implemented/bip108_multidimensional-arrays-and-slices.md)), `range of T`, `exception`, `fn`, `overload`, or Java class/interface.                                                                                                                                                                           | Meta-types (`ClassValue`, `Module`, `JavaPackage`, `TypeAlias`) which denote declarations/namespaces rather than runtime data instances. |
| **Binding Mutability**   | Whether a *variable or field slot* may be rebound via `=` (`def` = non-reassignable; `var` = reassignable, `BIP034`).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   | Reference capabilities (`const`/`mut`, `unique`/`borrowed`/`shared`) and deep immutability.                                              |
| **Reference Capability** | A cell of the **2×3 capability grid** `{const, mut} × {unique, borrowed, shared}` (`org.babblelang.analysis.model.Capability`, paired with `Type` via `QualType`) attached orthogonally to every parameter, receiver (`this`), return slot, local binding, field, array element, and generic type argument — backed locally by `AliasHeap` and `BorrowLiveness` (`BIP053-I2`/`I3`).                                                                                                                                                                                                                                     | Pure Data Types (`Type`) and Pony's type-bundled capabilities (see §6.2).                                                                |
| **Deep Immutability**    | Guarantee that *no live `mut` reference reaches any mutable state anywhere in the value's graph*. Arises from two complementary sources: **(1) intrinsic mode-crossing Data Types** (`ModalKindTable.isDeeplyImmutable`: core scalars, `null`, `enum`, `range of T`, stateless `object`s, `record`s and `def`-only `class`es whose fields/captures are all `const shared` or deeply immutable, and curated `immutable` Java classes), and **(2) Hierarchy 2 deep-immutable capabilities** (`const unique` and `const shared`, gated by `AliasHeap.isDeeplyUnique` at `freeze`, forbidding `mut shared ⇒ const shared`). | Binding immutability (`def`), shallow read-only views (`const borrowed`), and value identity (`ModalKindTable.hasValueIdentity`, §3.3).  |
| **Function Effect**      | Behavioral and relational contract on invoking a callable (`EffectSet` / `Purity` / `CallContract`: `@HERMETIC`, `@DETERMINISTIC`, `@NOTHROW`, `@TERMINATING`, plus 5 algebraic laws and `fn calling f` forwarding).                                                                                                                                                                                                                                                                                                                                                                                                    | Reference capabilities of individual parameter/receiver/return slots.                                                                    |
| **Axiom (`axiom`)**      | An audited static trust declaration asserting a Data Type invariant (`class notnull`, `immutable`, future `send`/`sync`), Reference Capability (`const`/`mut`, `borrowed`/`shared`/`unique`, `fresh`), or Function Effect (`pure`, `volatile`, `nothrow`, `associative`, ...) across a boundary the compiler cannot verify structurally (primarily Java/Wasm host interop).                                                                                                                                                                                                                                             | Compiler-verified Babble declarations.                                                                                                   |

### 2.2 Three Distinct Kinds of Immutability

The single most common mental-model trap in Babble is conflating **binding**, **read-only view**, and **deep graph** immutability. They belong to three different mechanisms:

|                                                     Kind                                                     |                                            Surface Syntax                                             |                                        What Is Forbidden                                         |                                                     What Remains Allowed                                                     |
|--------------------------------------------------------------------------------------------------------------|-------------------------------------------------------------------------------------------------------|--------------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------|
| **1. Binding immutability** (`BIP034`)                                                                       | `def x = Box(1)` *(vs. `var x = Box(1)`)*                                                             | Reassigning `x = Box(2)`                                                                         | Mutating the object `x` points to (`x.val = 2`, if `Box.val` is `var` and `x` is `mut`)                                      |
| **2. Read-only view** (Hierarchy 2, `const borrowed`)                                                        | `fn (x: Box)` *(default `const borrowed`, vs. `fn (x: mut Box)`)*                                     | Mutating `x`, calling `fn mut` methods on `x`, or storing `x` past the call                      | Other aliases (including the caller) may still hold a `mut` reference to `x` and mutate it                                   |
| **3. Deep graph immutability** (Hierarchy 2 `const unique`/`const shared` + Hierarchy 1 mode-crossing types) | `def fb: unique Box = freeze(b)`, `def sb: shared Box = fb`, or deeply immutable `record`/`def`-class | Mutating *any* object reachable from the graph, *anywhere*, *forever* (zero `mut` aliases exist) | Freely sharing `const shared` across fields, collections, closures, and `const borrowed` views; FBIP reuse on `const unique` |

```babble
def b = Box(1)                         # 1. Binding is immutable (`def`); inferred `mut unique Box`
b.val = 2                              # OK: mutating `mut unique` local object
# b = Box(3)                           # ERROR: Cannot assign to immutable binding b (`def`)

def readOnly = fn (x: Box): int -> (   # 2. `x` is `const borrowed Box` (read-only view)
    # x.val = 9                        # ERROR: Cannot mutate const borrowed Box
    x.val                              # OK: reading through const borrowed reference
)

def fb: unique Box = freeze(b)   # 3. Deep immutability (`const unique Box`; `b` is @MOVED)
# b.val                                # ERROR: Variable b was moved
# fb.val = 9                           # ERROR: Cannot mutate const unique Box
def sb: shared Box = fb                # OK: demotes `fb` to `const shared Box` (freely shared)
# def m: mut shared Box = sb           # ERROR: `const shared` can never become `mut`
```

### 2.3 Master Layer 1 ↔ Layer 2 Translation Table

Following `BIP007` §3, `BIP016` §6.1, and `BIP053-D4`/`D10`, internal compiler states use **`@UPPERCASE`** / enum notation while user-facing Babble syntax is lowercase (plus TitleCase for nominal classes/interfaces and Java annotations). Capability words are written **on the type only** (`x: mut shared T`, `: mut unique R`, `list of mut T`), except for receiver modifiers on `fn` (`fn [const | mut] [borrowed | shared]`):

|       Hierarchy       |                             Layer 2 Surface Syntax                             |                               Layer 1 Internal Representation                                |       Default When Unwritten (Typed `fn` / `export` / `interface`)       |
|-----------------------|--------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------|--------------------------------------------------------------------------|
| **Data Types**        | `T?` / `T!`                                                                    | `Type.Union(T, NULL)` / non-null `T`                                                         | Non-nullable `T`                                                         |
| **Data Types**        | `A \| B`, `A & B`                                                              | `Type.Union`, `Type.Intersection`                                                            | —                                                                        |
| **Ref. Capabilities** | *(bare `T` in param / return / annotated local)* or `[const] borrowed T`       | `Capability.CONST_BORROWED`                                                                  | `const borrowed` *(read-only, non-escaping)*                             |
| **Ref. Capabilities** | `mut [borrowed] T` *(param / return / annotated local)* or `fn mut [borrowed]` | `Capability.MUT_BORROWED`                                                                    | `const borrowed`                                                         |
| **Ref. Capabilities** | *(bare `T` in stored field / collection / global)* or `[const] shared T`       | `Capability.CONST_SHARED`                                                                    | `const shared` in stored positions *(deeply immutable, storable)*        |
| **Ref. Capabilities** | `mut T` *(stored)* or `mut shared T` *(non-stored)* or `fn mut shared`         | `Capability.MUT_SHARED`                                                                      | `const shared` (stored) / `const borrowed` (non-stored)                  |
| **Ref. Capabilities** | `[const] unique T` *(non-stored only)*                                         | `Capability.CONST_UNIQUE`                                                                    | `const borrowed` *(produced only by `freeze`)*                           |
| **Ref. Capabilities** | `mut unique T` *(non-stored only)*                                             | `Capability.MUT_UNIQUE`                                                                      | `const borrowed` *(inferred on fresh allocations)*                       |
| **Ref. Capabilities** | `move(x)` / `freeze(x)`                                                        | `ValueRef.MOVED` / `TransferKind.FREEZE` (`AliasHeap.isDeeplyUnique` + `BorrowLiveness`)     | Implicit `freeze` on temporaries; explicit `move`/`freeze(...)` on names |
| **Function Effects**  | `fn (...)` *(typed)*                                                           | `@HERMETIC @DETERMINISTIC` (`Purity.PURE` or `CONTEXTUALLY_PURE`)                            | Pure-by-default (`@NOTHROW` & `@TERMINATING` inferred on bodies)         |
| **Function Effects**  | `fn volatile (...)`                                                            | `@HERMETIC`, `!@DETERMINISTIC` (`Purity.SIDE_EFFECT_FREE` / `CONTEXTUALLY_SIDE_EFFECT_FREE`) | `@DETERMINISTIC`                                                         |
| **Function Effects**  | `fn io (...)`                                                                  | `!@HERMETIC`, `!@DETERMINISTIC` (`Purity.IMPURE`)                                            | `@HERMETIC @DETERMINISTIC`                                               |
| **Function Effects**  | `fn nothrow (...)`                                                             | `@NOTHROW` (`Effect.NOTHROW`)                                                                | Inferred on bodies; not required on abstract signatures                  |
| **Function Effects**  | `idempotent`, `commutative`, `associative`, `monotone`, `injective`            | `Effect.IDEMPOTENT` .. `Effect.INJECTIVE`                                                    | Absent (inferred where structurally provable)                            |
| **Function Effects**  | `fn calling f (...)`                                                           | `Type.Function.forwardedEffectParams` / `capturedCallings`                                   | Direct effects only                                                      |
| **Function Effects**  | `forever (...)`                                                                | Suppresses `@TERMINATING` check on intentional non-termination                               | `@TERMINATING` inferred via `SizeChangeTermination`                      |

*(Unannotated locals `def x = e` infer both data type and capability from `e`; completely untyped inline lambdas `fn (x) -> (...)` with no effect keywords, no parameter types, and no `: R` return type infer effects and capabilities from their body and call sites per `BIP016-D3` and `BIP053`.)*

---

## 3. Hierarchy 1 — Data Types

Data types classify **what a value is** and **what operations exist on it**. Under `BIP053-D14`, `Type` is strictly capability-free: there is no `frozen T` wrapper in Hierarchy 1. Subtyping (`A <: B`) means any value of type `A` can be used where `B` is expected (with compile-time recorded numeric widening `byte` → ... → `double` where applicable).

### 3.1 The Data-Type Lattice

```mermaid
flowchart TB
    N["nothing (return / throw)"]
    NULL["null"]
    SCAL["Numeric chain: byte <: short <: int <: long <: float <: double\nOther scalars: bool, char, string"]
    NOM["Concrete types: record, class, object, enum / enum of T,\narray of T, range of T, list/set/map/entry, fn, Java classes"]
    IFACE["Interfaces & Intersections\n(I1 extends I2; A & B <: A and B)"]
    UNION["Unions (A | B) and Nullables (T? = T | null)"]
    ANY["any (non-null top)"]
    ANYQ["any? (universal top)"]

    N --> SCAL --> UNION
    N --> NOM --> IFACE --> UNION
    N --> NULL --> UNION
    UNION --> ANY --> ANYQ
    NULL --> ANYQ
```

Key lattice laws:
- **Strict null safety (`BIP008`):** `null` is **not** a subtype of `any` or any reference type `T`. Only `T?` (`Union(T, NULL)`) and `any?` accept `null`.
- **Single unified bounded lattice (`BIP053-D14`):** Because `frozen T` is retired and capabilities live orthogonally in Hierarchy 2, there is **one** non-null top `any` and **one** universal top `any?`. A `const shared Box` widens to `const shared any`, and a `mut shared Box` widens to `mut shared any`, while `mut shared Box ⇒ const shared any` is rejected by Hierarchy 2's transfer relation (`mut shared ⇒ const shared` is ❌).
- **Intersections (`BIP022`):** `A & B` is defined over interface types (`Type.Intersection`), normalized by flattening nested intersections, dropping `any` and duplicates, and dropping redundant supertypes (`Shape & Base` normalizes to `Shape` when `Shape extends Base`).
- **Type aliases (`BIP023`):** `def Name = type T` is 100% transparent — erased to `T` (plus any explicit capability written on the alias) during type resolution, introducing no distinct nominal type.
- **No class inheritance (`BIP002`, `BIP056`):** Babble `class`es, `record`s, and `enum`s are closed and final (cannot be subclassed); polymorphism flows strictly through `interface` inheritance (`implements` / `extends`), unions (`A | B`), and generics.

### 3.2 Variance Depends on Access Mode (`TypeVariance` + `BIP053-D11`)

Babble computes **per-type-parameter covariance** (`BIP011-D8`, `BIP032`, `BIP053-D11`) based on whether a container is accessed through a **mutable / owned / shared reference** (`readOnly = false`) or a **`const borrowed` view** (`readOnly = true`):

|                                        Generic Type                                         |                                        `mut` / `shared` / `unique` (`readOnly = false`)                                         |                                                                              `const borrowed` view (`readOnly = true`)                                                                               |
|---------------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `list of T`, `set of T`, `sortedset of T`, `array of (T, dims...)`, `slice of (T, dims...)` | **Invariant** in both element type `T` and element capability `cap(T)` *(prevents heap pollution)*                              | **Covariant** in `T` (`list of Dog <: list of Animal`) and element capability compared by view `≤:` (`list of mut Box <: list of Box`)                                                               |
| `map of (K, V)`, `sortedmap of (K, V)`                                                      | **Invariant** in `K`, `V`, and their capabilities                                                                               | **Covariant** in `K`, `V`, and their capabilities via `≤:`                                                                                                                                           |
| `Iterable of T`, `Iterator of T`                                                            | **Invariant** in `T` and `cap(T)`                                                                                               | **Covariant** in `T` and `cap(T)` via `≤:`                                                                                                                                                           |
| `range of T`, `entry of (K, V)`, `java.util.Optional<T>`                                    | **Covariant** *(inherently immutable)*                                                                                          | **Covariant**                                                                                                                                                                                        |
| Babble `record` / `class` / `interface` of `T`                                              | **Covariant** only if *every* member/field uses `T` strictly in positive positions (no `var` fields, no `mut` or contra params) | **Covariant** (with `cap(T)` compared by `≤:`) iff every `const`-callable member uses `T` strictly in positive positions *(contravariant `const` params still force invariance, e.g., `Sink of T`!)* |

```babble
def printNames = fn (animals: list of Animal): void -> ( ... )
def dogs = list of Dog ()
printNames(dogs)          # OK: `animals` is `const borrowed (list of const borrowed Animal)` -> covariant!

def addCat = fn (animals: mut list of mut Animal, c: mut shared Cat): void -> ( animals.add(c); null )
# addCat(dogs, Cat())     # ERROR: `mut` slot is invariant (prevents storing a Cat in `list of Dog`)
```

### 3.3 Deep Immutability via Mode Crossing (`ModalKindTable`)

Rather than re-traversing every field of a type on each call, Babble classifies each `TypeDescriptor` once using **mode crossing** (`BIP027` §3.3, widened in `BIP053-I3` §4.9): a type's `ModalKind` records which modal axes its values cross and which of its type parameters (`deps`) must cross them too. Any type `T` with `ModalKindTable.isDeeplyImmutable(T) == true` **collapses all 6 cells of Hierarchy 2 into one equivalence class** — values are freely copied, stored, returned, and passed without moving or capability annotations (writing `mut int` or `shared string` is diagnosed as redundant).

Deeply immutable (mode-crossing) types are:
- The 9 core scalars (`byte`..`string`), `null`, and `range of T`.
- Closed nominal `enum`s (`BIP056-D8`, `ModalKind.ALWAYS`, both symbolic `enum` and value-backed `enum of T` whose backing type must itself be deeply immutable) and stateless non-capturing `object`s.
- `record`s whose fields are all `const shared` or deeply immutable (evaluated as a **greatest fixpoint** so recursive immutable records like linked lists cross cleanly).
- **`def`-only `class`es (`BIP053` §4.9):** classes with **no `var` fields** and every `def` field `const shared` or deeply immutable. Because `BIP040` enforces definite single assignment on `def` fields and Babble has no class inheritance, such an instance cannot change after construction.
- For local `record`, `class`, or `object` declarations inside a function, every captured enclosing binding must also be a `def` whose capability is `const shared` or deeply immutable.
- Curated `immutable` Java classes whose type arguments cross.
- Any `class` with `var` or `mut` fields, any mutable collection/array, any open `interface`, and `any` do **not** cross (`ModalKind.NEVER`) — instances of these achieve deep immutability through Hierarchy 2 (`const unique` / `const shared`).

> **`isDeeplyImmutable` vs. `hasValueIdentity`:** `ModalKindTable.hasValueIdentity` (which gates `-O2` `AeGraphExtractor` CSE and `HirLicmPass` hoisting when `same()` compares by value) is **strictly stronger** than `isDeeplyImmutable` and does **not** widen to `def`-only `class`es, because `same(Sphere(...), Sphere(...))` checks reference identity. `hasValueIdentity` covers only core scalars, `null`, canonical `enum` singletons, `range`s of value-identity elements, and top-level non-capturing `record`s whose fields recursively satisfy `hasValueIdentity`.

### 3.4 What Exists at Runtime vs. What Is Erased

- **Reified at runtime:** Nominal Babble `class`/`record`/`object`/`enum`/`interface` tags (`ClassShape`, JVM classes/`java.lang.Enum`/interfaces, WasmGC `$TypeDesc` and enum singletons), `array of T` element class (`ArraySupport`), and scalar/Java classes — usable in `x is T`, `match` type patterns, and `x as T`.
- **Purely static (zero runtime tag):** All `Capability` annotations, generic type arguments (`list of int`), and `Type.Function` effects/capabilities.
- **Capability-preserving narrowing & `as` (`BIP053-D5`):**
  - When the runtime test verifies the **entire** narrowed data type (a non-generic class, record, enum, object, or interface, or a generic whose type arguments are all verified or `any?`), narrowing (`is`, `match`) and `as` **keep the source's capability** (e.g., narrowing `x: const shared any` via `if x is Box` yields `x: const shared Box`; narrowing `x: mut shared any` yields `x: mut shared Box`).
  - When the runtime test **cannot verify type arguments** (erased generics such as `list of string`, JVM-covariant arrays such as `array of string?`), narrowing yields **`const borrowed`** — the only sound typing, preventing heap pollution without needing any side-table (`EffectFlowState.readOnlyNarrowedKeys` is retired).
  - An explicit capability in `x as Cap T` must be reachable from the source via the view relation `≤:` (`as` never adds `mut` and never changes ownership).

> **Compiler realization:**
> - [`Type.java`](../../../babble-core/src/main/java/org/babblelang/analysis/model/Type.java) — AST-free, capability-free sealed hierarchy of value types (`Simple`, `Union`, `Intersection`, `Array`, `Function`, `Instance`, `JavaInstance`, `TypeVar`) and meta-types (`Overloaded`, `TypeAlias`, `ClassValue`, `CoreCollection`, `ArrayOfFactory`, `Module`, `JavaPackage`, `JavaClassValue`, `JavaMethod`, sentinels `ERROR`/`NOTHING`); paired with [`QualType.java`](../../../babble-core/src/main/java/org/babblelang/analysis/model/QualType.java) and [`TypeDescriptor.java`](../../../babble-core/src/main/java/org/babblelang/analysis/model/TypeDescriptor.java).
> - [`TypeAlgebra.java`](../../../babble-core/src/main/java/org/babblelang/analysis/types/TypeAlgebra.java) — subtyping, assignability, union/intersection normalization, view-aware generic/array checks, and `functionRelates`.
> - [`TypeVariance.java`](../../../babble-core/src/main/java/org/babblelang/analysis/types/TypeVariance.java) — per-parameter polarity analysis parameterized by `readOnly` (`false` vs. `true`).
> - [`ModalKindTable.java`](../../../babble-core/src/main/java/org/babblelang/analysis/types/ModalKindTable.java) — cached per-`TypeDescriptor` mode-crossing table (`Axis.CONTENTION`, `Axis.PORTABILITY`, `isDeeplyImmutable`, `hasValueIdentity`) shared by `TypeChecker` and `EffectChecker`.

---

## 4. Hierarchy 2 — Reference Capabilities

Reference capabilities describe **how a specific binding, parameter, receiver (`this`), return slot, field, or generic element accesses an object graph**. They are orthogonal to the object's nominal Data Type (`BIP053-D14`) and form a **2×3 capability grid** (`BIP053-I3`) backed by a finite-height **`AliasHeap`** and intra-procedural **`BorrowLiveness`** (`BIP053-I2`).

### 4.1 The 2×3 Capability Grid, Relations & Position Defaults

Every reference carries a capability `(Mutability, Ownership)` in:

$$\{\,\texttt{const},\; \texttt{mut}\,\} \;\times\; \{\,\texttt{unique},\; \texttt{borrowed},\; \texttt{shared}\,\}$$

|              Ownership \ Mutability               |                                                                                            **`const`** *(no writes through this reference; default when omitted)*                                                                                             |                                                                                                             **`mut`** *(writes allowed through this reference)*                                                                                                             |
|---------------------------------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **`unique`** *(sole owner, linear)*               | **`const unique`** *(surface: `unique T` / `const unique T`)* — **sole-owned & deeply immutable.** Produced only by `freeze` (gated by `AliasHeap.isDeeplyUnique`). Demotes to `const shared` when aliased or stored; unlocks `FbipReusePass` in-place reuse. | **`mut unique`** *(surface: `mut unique T`)* — **sole reference to the root.** Mutable privately even inside a pure function (`BIP007-D6`). Deep graph uniqueness is tracked by `AliasHeap`; freezes via `freeze(x)` (or implicit on temporaries); demotes to `mut shared`. |
| **`borrowed`** *(frame-local loan, non-storable)* | **`const borrowed`** *(default bare `T` in params/returns/annotated locals; explicit `[const] borrowed T`)* — **read-only call-scoped view.** Accepts all 6 capabilities; cannot escape or write; promises nothing about writes through other aliases.        | **`mut borrowed`** *(surface: `mut [borrowed] T` in params/returns/annotated locals)* — **call-scoped mutable loan** with `BIP007-D9` shallow call-site exclusivity; cannot escape past the call.                                                                           |
| **`shared`** *(storable, may escape)*             | **`const shared`** *(default bare `T` in stored heap positions; `[const] shared T` elsewhere)* — **deeply immutable shared reference.** Zero live `mut` references reach any node of its graph (subsuming retired `frozen T`).                                | **`mut shared`** *(surface: `mut T` in stored positions; `mut shared T` elsewhere)* — **aliased mutable reference.** Multiple mutable aliases may coexist; **can never transfer to `const shared`**.                                                                        |

#### Transfer (`⇒`) vs. View (`≤:`), Joins (`⊔`), and Viewpoint Adaptation (`▷`)

The grid carries **two distinct relations** (`BIP053-D1`, `BIP053-D2`), because binding-point transfers may consume or demote a source binding, whereas comparisons under type constructors cannot:

1. **Transfer (`s ⇒ t`, at binding points: arguments, returns, locals, fields, elements, branch joins):**
   With the ownership order $\texttt{unique} \le \texttt{shared} \le \texttt{borrowed}$, the **implicit** rule is one line:
   $$s \Rightarrow t \iff \mathrm{own}(s) \le \mathrm{own}(t) \;\wedge\; \Big(\mathrm{mut}(s) = \mathrm{mut}(t) \;\vee\; \big(\mathrm{mut}(s) \wedge t = \texttt{const borrowed}\big)\Big)$$
   The **explicit** rule adds `freeze` (`mut unique ⇒ const unique` and `mut unique ⇒ const shared`, gated by `AliasHeap.isDeeplyUnique` and `BorrowLiveness`). In words: *a reference drops `mut` only into a read-only loan (`const borrowed`) or via `freeze`.* Each allowed transfer classifies what happens to the source binding: **M** (move, `@MOVED`), **D** (irreversible demote `unique → shared`), **L** (loan, pinned by `BorrowLiveness` while live), **C** (copy), or **F** (one-way freeze):

   |   Source \ Target    | `const unique` | `mut unique` | `const borrowed` | `mut borrowed` |               `const shared`                | `mut shared` |
   |----------------------|----------------|--------------|------------------|----------------|---------------------------------------------|--------------|
   | **`const unique`**   | ✅ **M**        | ❌            | ✅ **L**          | ❌              | ✅ **D** *(source → `const shared`)*         | ❌            |
   | **`mut unique`**     | ✅ **F**        | ✅ **M**      | ✅ **L**          | ✅ **L**\*      | ✅ **F** then **D**                          | ✅ **D**      |
   | **`const borrowed`** | ❌              | ❌            | ✅ **L**          | ❌              | ❌                                           | ❌            |
   | **`mut borrowed`**   | ❌              | ❌            | ✅ **L**          | ✅ **L**        | ❌                                           | ❌            |
   | **`const shared`**   | ❌              | ❌            | ✅ **L**          | ❌              | ✅ **C**                                     | ❌            |
   | **`mut shared`**     | ❌              | ❌            | ✅ **L**          | ✅ **L**        | **❌ (LOAD-BEARING: mutable aliases exist)** | ✅ **C**      |

   *\*A `mut unique` argument passed to `mut borrowed` stays `mut unique` only if the callee is hermetic and stores nothing non-unique into its graph (`BIP007-D6`); otherwise `CallTransfer` demotes its `AliasHeap` node to `LOCAL_FRESH`.*

2. **View (`s ≤: t`, under type constructors and explicit `as` targets):** keeps only identity and loans (never moves, demotes, or freezes in place):
   $$s \le: t \iff s = t \;\vee\; \big(\mathrm{own}(t) = \texttt{borrowed} \;\wedge\; (\mathrm{mut}(s) = \mathrm{mut}(t) \vee \neg\,\mathrm{mut}(t))\big)$$

3. **Joins (`a ⊔ b`, branch merges & `var` reassignments):** least upper bound in the implicit transfer order (top is `const borrowed`; never freezes):

   - Same mutability: `const unique ⊔ const shared = const shared`, `mut unique ⊔ mut shared = mut shared`, `mut borrowed ⊔ mut * = mut borrowed`.
   - Any mixed mutability (`const * ⊔ mut *`) or anything `⊔ const borrowed` yields **`const borrowed`**.
4. **Viewpoint adaptation (`cap(base) ▷ cap(field/element)` on reads):**

   |       Base `x` \ Field or Element `f`        | `const shared` *(or deeply immutable)* |   `mut shared`   | `const borrowed` *(view element)* |
   |----------------------------------------------|----------------------------------------|------------------|-----------------------------------|
   | `const unique` / `const shared`              | `const shared`                         | `const shared`   | `const borrowed`                  |
   | `const borrowed`                             | `const shared`                         | `const borrowed` | `const borrowed`                  |
   | `mut unique` / `mut borrowed` / `mut shared` | `const shared`                         | `mut shared`     | `const borrowed`                  |

   - **Writes** `x.f = e` require a `mut` base and `e ⇒ cap(f)`. Storing a non-unique value into a `mut unique` base demotes its `AliasHeap` node to `LOCAL_FRESH`, blocking a later `freeze`.
5. **Position defaults & generic type parameters (`BIP053-D4`, `BIP053-D10`, `BIP053-D11`, `BIP053-D15`):**
   - **Parameters, returns, and annotated locals:** bare `T` = `const borrowed`, `mut T` = `mut borrowed`, `shared T` = `const shared`, `mut shared T` = `mut shared`, `unique T` = `const unique`, `mut unique T` = `mut unique`.
   - **Stored heap positions** (fields, concrete collection/array elements, globals, type arguments under `mut`/`shared`/`unique` containers): bare `T` = **`const shared`**, `mut T` = **`mut shared`**; `borrowed` is forbidden, and `unique` is allowed only on `private` instance fields (`BIP109`).
   - **Read-only-covariant type argument of a `const borrowed` view** (e.g., `xs: list of T`): bare `T` = `const borrowed T` ("either"; reads are non-storable), `shared T` = `const shared T` (accepts only collections of `const shared` elements; reads are storable), `mut T` = `mut shared T`.
   - **Generic functions vs. generic types (`BIP053-D11`):** a generic *function*'s type parameters are capability-free (each occurrence takes its capability from its position), whereas a generic *type*'s parameters carry a stored capability `cap(T)` (`const shared` or `mut shared`, overridable on non-storing method parameters via explicit `borrowed T`, e.g. `TreeMap.get(key: borrowed K): V?`).
   - **Per-arm union capabilities (`BIP053-D15`):** `shared A | B` applies `shared` to the whole union; per-arm prefixes after `|` (`int | mut Box`, `null | mut Box`) are allowed when all non-deeply-immutable arms agree and diagnosed when they conflict (`mut Box | shared Other`).
   - **Function subtyping:** contravariant in parameter capabilities via implicit `⇒` (`fn (x: T) <: fn (x: shared T) <: fn (x: unique T)` and `fn (x: T) <: fn (x: mut T)`), covariant in return capability via implicit `⇒` (`fn (): unique R <: fn (): shared R <: fn (): R`).

#### Deep-Immutability Soundness Invariant ($\mathcal{I}$)

> **Invariant ($\mathcal{I}$, `BIP053` §4.8):** *If a reference has capability `const unique` or `const shared`, then no live `mut` reference (`mut unique`, `mut borrowed`, or `mut shared`) reaches any node of its graph.*

Every rule of the grid preserves $\mathcal{I}$: `const unique` is created only by `freeze` (gated by `AliasHeap.isDeeplyUnique` and `BorrowLiveness`), `const shared` never arises from `mut shared`, `const` never produces `mut` through transfer/view/reads/narrowing/`as`, and `CapabilityVerifier` independently cross-checks the final `TypedProgramTree` under `babble.verify=true`.

### 4.2 Ownership Lifecycle State Machine

```mermaid
stateDiagram-v2
    [*] --> mut_unique: "fresh alloc / pure init / : mut unique R"
    mut_unique --> mut_unique: "move(x) — invalidates source (@MOVED)"
    mut_unique --> const_unique: "freeze(x) / implicit on temp\n(AliasHeap.isDeeplyUnique + BorrowLiveness; irreversible)"
    mut_unique --> mut_shared: "alias / store / pass to mut shared (demote D, irreversible)"
    mut_unique --> mut_borrowed: "loan L to mut borrowed (stays mut unique if hermetic*)"
    mut_unique --> const_borrowed: "loan L to const borrowed (stays mut unique*)"

    const_unique --> const_unique: "move(x) — invalidates source (@MOVED)"
    const_unique --> const_shared: "alias / store / pass to shared (demote D, irreversible)"
    const_unique --> const_borrowed: "loan L to const borrowed (stays const unique*)"

    mut_shared --> mut_borrowed: "loan L (stays mut shared)"
    mut_shared --> const_borrowed: "loan L (read-only view; NO transition to const_shared!)"
    const_shared --> const_borrowed: "loan L (stays const shared)"

    mut_borrowed --> mut_borrowed: "re-borrow L (shallow exclusivity)"
    mut_borrowed --> const_borrowed: "read-only re-borrow L"
    const_borrowed --> const_borrowed: "re-borrow L"
```

- *Loan pinning (`*`):* while any live `borrowed` binding or already-evaluated operand of an unfinished expression reaches a node of `x`'s mutable graph, `BorrowLiveness` blocks moving or freezing `x` (`BIP053` §4.6).
- *Locals only:* `unique` ownership is tracked on non-captured function-local bindings and temporaries. Fields, module globals, statics, and captured bindings are never `unique`.

### 4.3 `AliasHeap`, Strong Updates, `LOCAL_FRESH`, and `BorrowLiveness` (`BIP053-I2`)

Babble tracks local points-to and ownership provenance on a **finite-height points-to/region graph** (`AliasHeap`, `NodeId → HeapNode`) over canonical `TypedTree` — replacing the earlier flat `Reachability.Origin` + `PathKey` model:

- **Three-level `Ownership` lattice (`UNIQUE > LOCAL_FRESH > SHARED`):**
  - `UNIQUE`: deeply sole-owned subgraph (fresh allocation or `unique` parameter). Passes `AliasHeap.isDeeplyUnique` (skipping frozen/`const shared` and deeply immutable subgraphs, since nothing writes them), gating `freeze` and transfers into `unique` slots.
  - `LOCAL_FRESH`: fresh local outer shell holding non-unique elements or aliased internal references (e.g., a local `list` collecting `borrowed`/`shared` elements). Cannot be frozen or returned as `unique`, **yet its outer shell stays locally mutable inside a pure function**.
  - `SHARED`: potentially aliased, external, or escaped object (all non-`unique` parameters, `this`, globals, escaped allocations).
- **Sound strong field & indexed-element updates (`BIP053-D7`):** on a singleton, non-summary, `UNIQUE`/`LOCAL_FRESH` node not pinned by a live closure (`HeapNode.allowsStrongUpdate()`), field writes replace `fields[f] = rhs.nodes` (`p.a = b; p.a = Box(4)` drops `b` from `reachable(p)`). Loop allocations use **Balakrishnan–Reps recency abstraction** (`AllocSite(typedNodeId, recent)`), merging previous iterations into a `summary = true` node so strong updates remain sound across loop back-edges; exceptional edges are joined at every may-throw point via `StructuredFlow`.
- **Shell-encapsulated `private` fields (`BIP002-D10`, `BIP051`):** `FieldProj(This, f)` omits `Region(This)` while `f` never escapes `this` and is written only with fresh/deeply-immutable values, keeping `std/` container backing-array updates shallow (`deepMutThis == false`).
- **Root-based provenance & sound `mayAlias`:** `exposes(H, r)` (downward) computes escape/`ReturnRecipe` provenance; `owners(H, n)` (upward) attributes writes to every parameter/`this`/`External` that can reach `n`; `mayAlias(H, a, b)` conservatively treats any two `SHARED` nodes without distinct `AllocSite`s as potentially aliasing (certifying `for`-loop `nothrow` and `@TERMINATING` soundness); `mut` calls havoc their reachable argument graphs (adding `External` for non-hermetic callees).
- **Intra-procedural `BorrowLiveness` (`BIP053` §4.6):** combines backward `Liveness` over `TypedTree` with `AliasHeap` and `CoreEffectAnalyzer`'s in-flight operand stack, so returned borrows (`def v = id(u)`) lock `u` against `move`/`freeze` exactly while `v` (or an in-flight call operand like `sneaky(borrowChild(h), freeze(h))`) is live — with zero lifetime annotations (`'a`).

### 4.4 Two Strengths of `mut` Exclusivity (`BIP007-D9`, `BIP053` §1.6)

1. **Plain `mut` (shallow static bug catcher):** At any call site, `AliasHeap.staticallyAliases` rejects passing two arguments (or `this`) where at least one is `mut` if they statically resolve to the same node or overlapping path projection (`a` overlaps `a.x`; `a.x` and `a.y` stay disjoint; `xs` overlaps `xs.get(i)`). The default of an omitted parameter counts as an argument when it names an outer value, an earlier parameter, `this`, or a field of one of these. Plain `mut` grants **permission to mutate**, *not* deep non-aliasing — `swap(p.a, p.b)` is accepted even for `Pair(x, x)`. No soundness invariant relies on this shallow check (`BIP053` §1.6).
2. **`unique` (deep graph disjointness):** Because `AliasHeap.isDeeplyUnique` proves every mutable node reachable from a `unique` reference is reachable *only* through it, a `unique` graph is deeply disjoint from every other argument, `this`, captured variable, and global by construction — driving `freeze` soundness, optimizer no-alias reasoning, and `FbipReusePass` reuse.

```babble
def swap = fn (a: mut Box, b: mut Box): void -> ( ... )
def x = Box(1)
def alias: mut shared Box = x   # demotes `x` to `mut shared Box`
# swap(x, alias)                # ERROR: Exclusivity error — `x` and `alias` may refer to the same object
```

> **Compiler realization:**
> - [`Capability.java`](../../../babble-core/src/main/java/org/babblelang/analysis/model/Capability.java) & [`QualType.java`](../../../babble-core/src/main/java/org/babblelang/analysis/model/QualType.java) — the 2×3 enum, `transfer`/`implicitTransfer`, `view`, `join`, `adapt`, `resolve`, and `guaranteesDeepImmutability()`.
> - [`Type.java`](../../../babble-core/src/main/java/org/babblelang/analysis/model/Type.java) & [`EffectSet.java`](../../../babble-core/src/main/java/org/babblelang/analysis/model/EffectSet.java) — store `Capability` on `Type.Parameter`, `Type.Function.returnCapability`, `Type.Array.elementCapability`, `Type.Instance`/`Type.JavaInstance` `typeArgCapabilities`, and receiver flags.
> - [`AliasHeap.java`](../../../babble-core/src/main/java/org/babblelang/analysis/effects/AliasHeap.java), [`BorrowLiveness.java`](../../../babble-core/src/main/java/org/babblelang/analysis/effects/BorrowLiveness.java), [`Liveness.java`](../../../babble-core/src/main/java/org/babblelang/analysis/typed/Liveness.java), [`StructuredFlow.java`](../../../babble-core/src/main/java/org/babblelang/analysis/typed/StructuredFlow.java) — AST-free points-to graph, borrow conflict checking, backward liveness, and structured dataflow joins.
> - [`EffectEscapeRules.java`](../../../babble-core/src/main/java/org/babblelang/analysis/effects/EffectEscapeRules.java) & [`CapabilityVerifier.java`](../../../babble-core/src/main/java/org/babblelang/analysis/effects/CapabilityVerifier.java) — transfer/view/freeze enforcement and fail-closed post-analysis verification under `babble.verify=true`.

---

## 5. Hierarchy 3 — Function Effects & Algebraic Laws

Function effects characterize **what executing a callable can observe or modify** and **which algebraic equivalences optimizers and callers may rely on**.

### 5.1 The OPAL 5-Point Purity Lattice

Under the hood (`BIP027-I5`), both Babble callables and Java `axiom`/bytecode profiles share a 5-point **OPAL-style `Purity` lattice** generated by three orthogonal bits — *mutates arguments* (`mut`), *reads non-deterministic external state* (`volatile`), and *non-hermetic global writes / I/O* (`io`):

```mermaid
flowchart TB
    P["PURE\n@HERMETIC @DETERMINISTIC, no mut\nSurface: fn (x: T): R"]
    SEF["SIDE_EFFECT_FREE\n@HERMETIC, !@DETERMINISTIC, no mut\nSurface: fn volatile (x: T): R"]
    CP["CONTEXTUALLY_PURE\n@HERMETIC @DETERMINISTIC, has mut\nSurface: fn (x: mut T): R"]
    CSEF["CONTEXTUALLY_SIDE_EFFECT_FREE\n@HERMETIC, !@DETERMINISTIC, has mut\nSurface: fn volatile (x: mut T): R"]
    IMP["IMPURE\n!@HERMETIC, !@DETERMINISTIC\nSurface: fn io (x: T): R"]

    P --> SEF
    P --> CP
    SEF --> CSEF
    CP --> CSEF
    CSEF --> IMP
```

- **Subtyping is covariant (upward in the diagram is stronger `<:`):**
  $$\texttt{fn nothrow ()} \; <:\; \texttt{fn ()} \; <:\; \texttt{fn volatile ()} \; <:\; \texttt{fn io ()}$$
- **Why `volatile` is separated from `io`:** Reading a clock (`Instant.now()`) or file (`Files.readString`) mutates nothing (`@HERMETIC`), so it cannot corrupt memory or alias state — yet it is **not** `@DETERMINISTIC`, so `-O1`/`-O2` must never CSE or memoize it across time.

### 5.2 Orthogonal Evaluation, Termination & Algebraic Properties

|                      Property                       |  Category  |                                                                                    Meaning                                                                                     |                                               Primary Consumer                                                |
|-----------------------------------------------------|------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------|
| **`nothrow`** (`@NOTHROW`)                          | Evaluation | Guaranteed never to throw an exception on well-typed inputs (restored when caught by matching `try`/`catch`, `BIP028`).                                                        | Guard-safe hoisting (`HirLicmPass`), predicate reordering (`HirPredicateReorderPass`), dead-call elimination. |
| **`@TERMINATING`** *(inferred; `forever` opts out)* | Evaluation | Guaranteed to terminate in finite steps (Ben-Amram & Lee size-change termination `SizeChangeTermination` + `AliasHeap.mayAlias`-certified finite-collection `for` loops).      | Dead pure-expression elimination (`HirDcePass`) and `Unused pure expression` compile errors (`BIP007-D8`).    |
| **`idempotent`**                                    | Algebraic  | Value form (`fn (T): T`): $f(f(x)) = f(x)$. Effect form (`mut`/`io` axiom): executing twice has same post-state as once.                                                       | `HirAeGraphPass` collapse (`f(f(x)) -> f(x)`), retry safety.                                                  |
| **`commutative`**                                   | Algebraic  | Value form (`fn (T, T): R`): $f(a, b) = f(b, a)$. Effect form (`mut`): $s.f(a); s.f(b) \equiv s.f(b); s.f(a)$.                                                                 | Canonical operand ordering in `EGraph`, order-independent accumulation.                                       |
| **`associative`**                                   | Algebraic  | Binary `fn (T, T): T`: $(a \oplus b) \oplus c = a \oplus (b \oplus c)$. *(Wrapping `int`/`long` `+` is associative; IEEE-754 `float`/`double` `+` is NOT unless axiomatized.)* | Pairwise loop tree reduction (`BIP042`), parallel tree reductions (`BIP043`).                                 |
| **`monotone`**                                      | Relational | $x \le y \implies f(x) \le f(y)$. *(Wrapping `int`/`long` `+` is NOT monotone.)*                                                                                               | Range clamping, early exit, whole-range pruning (`BIP042`), `enum` ordinal ordering (`BIP056`).               |
| **`injective`**                                     | Relational | $x \ne y \implies f(x) \ne f(y)$.                                                                                                                                              | Equality/comparison cancellation (`f(a) == f(b) -> a == b`), `distinct` push-down (`BIP042`).                 |

**Which exception is raised ([BIP096](../04-implemented/bip096_exception-aware-optimizations-and-nothrow-inference.md), `BIP096-D4`).** When several operands of one expression throw, and each is pure, deterministic and terminating, the expression raises the exception of any one of them. `a() + b()` may raise either exception at `-O2`, inside `try` as well. It never returns normally when an operand throws, never raises an exception that no operand throws, and never moves an operand that has an effect or may not terminate. `literally (a() + b())` ([BIP048](../04-implemented/bip048_literally-optimization-guard.md)) keeps the left-to-right order. The laws above follow the same reading for functions that may throw: `f(a, b)` and `f(b, a)` throw for the same arguments.

### 5.3 Higher-Order Effect Forwarding (`BIP017`), `CallContract` (`BIP052`) & Trust Boundaries (`BIP019`, `BIP030`, `BIP053` §3)

- **`fn calling f`:** Higher-order functions declare `def apply = fn calling f (x: int, f: fn io (a: int): int): int -> (f(x))`. Calling `apply(1, fn (a: int) -> (a + 1))` evaluates `apply` as **pure**; calling `apply(1, fn io (a: int) -> (println(a); a))` evaluates it as **`io`** — instantiated in $O(k)$ via `SymbolicEffectSummary` bitvectors across functions, interfaces, closures (`capturedCallings`), and module boundaries.
- **Unified `CallContract` (`BIP052`):** Babble calls, core collections (`CallCollection`), `Iterable`/`Iterator`, Java calls, and SAM callbacks all lower into one AST-free `CallContract` semilattice (`SlotMode`, `ReturnRecipe`, `CallbackClause`, `CallbackReturnSink`) applied by a single 8-step `CallTransfer.apply(...)` + `CallbackTransfer` engine over `AliasHeap`.
- **Core boundary & three derivation modes (`BIP007` §3.1, `BIP053` §3):**
  1. **Inferred & verified** on Babble bodies, core collections, `Iterable`/`Iterator`, and `std/` modules (Bourdoncle WTO fixed-point + `AlgebraicVerifier` E-graph/derivative-sign domain + `SizeChangeTermination`).
  2. **Bytecode-analyzed** on closed Java methods via `BytecodeEffectAnalyzer` (conservative on `native`, mutable statics, and unverified escapes).
  3. **Curated `axiom` declarations** in [`babble-core/src/main/java/org/babblelang/axioms/`](../../../babble-core/src/main/java/org/babblelang/axioms/README.md) (`axiom pure`, `axiom volatile`, `axiom mut`, `axiom ... associative`, `class notnull`, `T!`), keeping assumptions strictly out of compiler code (`AxiomsTestCase`). External Java callees enter the core strictly as `CallContract`s (`BIP053` §3; tiered `VERIFIED`/`TRUSTED` verification pockets and default top contract are planned in [`BIP054`](../03-in-progress/bip054_java-interop-on-a-sound-core.md)).

> **Compiler realization:**
> - [`Effect.java`](../../../babble-runtime/src/main/java/org/babblelang/effects/Effect.java) — public `Effect` enum and host `@Pure`..`@IO` annotations (`babble-runtime`).
> - [`EffectSet.java`](../../../babble-core/src/main/java/org/babblelang/analysis/model/EffectSet.java) — Layer 1 bitmask & flags (`@HERMETIC`, `@DETERMINISTIC`, `@NOTHROW`, `@TERMINATING`, algebraic traits, receiver/return flags).
> - [`Purity.java`](../../../babble-core/src/main/java/org/babblelang/analysis/model/Purity.java) — OPAL 5-point lattice shared by Babble summaries and Java call profiles.
> - [`CallContract.java`](../../../babble-core/src/main/java/org/babblelang/analysis/model/CallContract.java), [`CallTransfer.java`](../../../babble-core/src/main/java/org/babblelang/analysis/effects/CallTransfer.java), [`CallbackTransfer.java`](../../../babble-core/src/main/java/org/babblelang/analysis/effects/CallbackTransfer.java) — unified `BIP052` call-site and callback transfer engine over `AliasHeap`.
> - [`SymbolicEffectSummary.java`](../../../babble-core/src/main/java/org/babblelang/analysis/model/SymbolicEffectSummary.java), [`AlgebraicVerifier.java`](../../../babble-core/src/main/java/org/babblelang/analysis/effects/AlgebraicVerifier.java), [`SizeChangeTermination.java`](../../../babble-core/src/main/java/org/babblelang/analysis/effects/SizeChangeTermination.java), [`BytecodeEffectAnalyzer.java`](../../../babble-core/src/main/java/org/babblelang/analysis/interop/BytecodeEffectAnalyzer.java).

---

## 6. Cross-Hierarchy Interactions, Bridges & Conceptual Seams

### 6.1 The Seven Explicit Bridges Between Hierarchies

The three hierarchies are orthogonal by default and interact **only** through seven well-defined bridges *(note: `BIP053-I3` retired the former `frozen T` Data Type and the former return-through-borrow smuggling gate because bare returns now default to `const borrowed`, so returning a borrowed reference can never launder mutability or escape)*:

#### Bridge 1 — `Type.Function` & `QualType` Unify All Three Hierarchies

A function type `fn <effects> (p1: C1 T1, ..., pn: Cn Tn): Cr R` carries Data Types (`T_i`, `R`), Reference Capabilities (`Parameter.capability`, receiver capability, `returnCapability`), and Function Effects (`EffectSet` + `calling`). Subtyping `actual <: target` checks all three simultaneously:
- **Contravariant in parameters:** `target.T_i <: actual.T_i` and `target.C_i ⇒ actual.C_i` (implicit transfer).
- **Covariant in return & effects:** `actual.R <: target.R`, `actual.Cr ⇒ target.Cr` (implicit transfer), and `actual.EffectSet <: target.EffectSet`.

#### Bridge 2 — `ModalKindTable` Mode Crossing *(Hierarchy 1 → Hierarchy 2, `BIP027-I5`, `BIP053` §4.9)*

When a Data Type `T` is deeply immutable (`ModalKindTable.isDeeplyImmutable(T)`: core scalars, `null`, `enum`, `range of T`, stateless `object`s, deeply immutable `record`s and `def`-only `class`es, curated `immutable` Java classes), all 6 cells of Hierarchy 2 collapse to one equivalence class. Values of `T` cross every transfer, view, storage, and return boundary with zero capability annotations.

#### Bridge 3 — `const borrowed` Unlocks Read-Only Generic Covariance *(Hierarchy 2 → Hierarchy 1, `TypeVariance` + `BIP053-D11`)*

Mutable generic containers (`list of T`, `array of T`, `map of (K, V)`, `Iterable of T`) are invariant under `mut`/`shared`/`unique` access, but become **covariant** in both element Data Type and element Capability (`≤:`) when viewed through a `const borrowed` Reference Capability (whenever `TypeVariance` proves the type parameter is read-only covariant, §3.2).

#### Bridge 4 — `mut unique` / `LOCAL_FRESH` + `hermetic mut` Inside Pure Functions *(Hierarchy 2 → Hierarchy 3, `BIP007-D6`, `BIP053-D6`)*

A pure-by-default function (`@HERMETIC @DETERMINISTIC`) forbids mutating parameters, `this`, or globals, **but allows mutating `mut unique` and `LOCAL_FRESH` local graphs** (and shell-encapsulated `private` `this.f` backing fields under `fn mut`) via `hermetic mut` methods (`list.add`, `map.put`, `fn mut` helpers) — eliminating Haskell-style `ST` monad ceremony while remaining 100% observationally pure.

#### Bridge 5 — `freeze` & Deeply Immutable Capabilities Into HIR Optimization *(Hierarchy 2 → Optimizer / HIR, `BIP053-D2`, `BIP053-D3`)*

`freeze(x)` (or implicit freeze on a temporary) transitions `mut unique ⇒ const unique` inside Hierarchy 2 as a zero-cost runtime identity no-op, gated by `AliasHeap.isDeeplyUnique` and `BorrowLiveness.checkNotBorrowed`. Once `const unique` or `const shared`, Invariant $\mathcal{I}$ guarantees zero live `mut` references reach the graph — feeding HIR `ExprMeta.frozen()` / `IrEffect.AliasClass.Frozen` (alongside mode-crossing types, **never `const borrowed`**) for `-O2` GVN/CSE and load forwarding, while `const unique` also unlocks `FbipReusePass` collection reuse (`list(from: move(xs))`).

```babble
def buildLookup = fn (): unique map of (string, int) -> (
    def m = map of (string, int) ()   # inferred `mut unique map of (string, int)`
    m.put("a", 1)                     # `hermetic mut` allowed in pure fn (Bridge 4)
    freeze(m)                   # `AliasHeap` proves `m` deeply UNIQUE -> `const unique`
)
def lookup: shared map of (string, int) = buildLookup()  # demotes to `const shared` (deeply immutable)
```

#### Bridge 6 — Closures & Local Classes *(All 3 Hierarchies, `BIP016` + `BIP034` + `BIP053-D12`)*

- Capturing an immutable `def` of a `const shared` or deeply immutable value captures **by value** (`IrEffect.PURE_NOTHROW`, no `Cell`) and keeps the closure `const shared` (and pure if its body is pure).
- Capturing any `mut` reference or **any `var` binding (even read-only**, since its `Cell` is shared with writers) makes the closure or local class `mut` (`mut unique` while fresh, `mut shared` once escaped); reading a captured `var` drops `@DETERMINISTIC` (`volatile`), and writing it drops `@HERMETIC` (`io`).
- Capturing any `borrowed` binding bounds a closure **or local class** (`BIP053-D12`) to `borrowed` (`const borrowed` or `mut borrowed`, with `AliasHeap` provenance reaching the captured target) — keeping it frame-local and enabling zero-copy `Iterable.iterator()` local iterator classes in `std/collections` and `std/func` with fail-fast `ConcurrentModificationException` and zero snapshot allocation.
- Live closures pin their captured `AliasHeap` nodes (`Liveness`-driven pinning, forbidding strong updates and `freeze` while the closure is live); `unique` locals cannot be captured.

#### Bridge 7 — Constructors (`init`, `BIP040`), `record`s & `enum`s *(All 3 Hierarchies)*

`init` constructors are pure-by-default (`@HERMETIC @DETERMINISTIC`), enforce definite single assignment on all `def` fields (`ACC_FINAL` on JVM, immutable `(field T)` on WasmGC), and yield a **`mut unique` fresh allocation** (or a mode-crossing deeply immutable value for `record`s and `def`-only `class`es whose fields are all `const shared` or deeply immutable). Enums (`BIP056`) declare no `init` constructors: enum constants are pre-allocated deeply immutable `ModalKind.ALWAYS` singletons initialized at declaration time and cannot be instantiated dynamically.

### 6.2 Conceptual Seams & Tensions (Candid Architectural Notes)

Documenting the clean model also means being candid about its four intentional design seams:

1. **Babble's 2×3 Grid vs. Pony's 6 Capabilities (`BIP053` §2):**
   Babble adopts Pony's load-bearing deny rule (`mut shared ⇒ const shared` is ❌), giving a direct correspondence (`mut unique` ≈ `iso`, `const unique` ≈ immutable `iso`, `const shared` ≈ `val`, `mut shared` ≈ `ref`, `const borrowed` ≈ frame-scoped `box`, `mut borrowed` ≈ frame-scoped mutable loan). Unlike Pony, Babble keeps capabilities **orthogonal** to `Type` (`BIP053-D14`), checks deep isolation via `AliasHeap` at `freeze` and `unique` transfers rather than restricting writes into `iso` statically, needs no `trn`/`tag`/`recover` blocks because borrows are frame-scoped, and keeps thread-safety separate in `ModalKindTable` + `BIP043`.
2. **No Storable Read-Only Alias & No Owned (`unique`) Fields (`BIP053-D9`, `BIP053` §1.2):**
   Stored heap positions carry only `const shared` (deeply immutable) or `mut shared` (mutable aliased). Babble deliberately omits both a 7th "storable read-only view of a still-mutable object" capability (stored Pony `box`) and `unique` elements, globals and public fields (whose safe reads under aliased owners require atomic swaps or cross-call borrow checking). Programs build mutably, then `freeze(x)` and share as `const shared`; stored read-only views remain a clean additive extension if ever needed. The one exception is a `private` instance field, which may be `unique` ([`BIP109`](../04-implemented/bip109_private-unique-fields.md)): a `var` field gives its value away only by `move(this.f)`, which leaves `null` behind, and a `def` field only lends it.
3. **Shallow `mut` Exclusivity vs. Rust's Borrow Checker (`BIP053` §1.6):**
   Because Babble runs on garbage-collected runtimes (JVM and WasmGC), memory safety does not require lifetime parameters (`'a`) or deep `&mut` exclusivity. Every soundness property (`pure` write attribution via `owners`, `const shared` deep immutability via `isDeeplyUnique`, `for`-loop certification via `mayAlias`, returned borrows via intra-procedural `BorrowLiveness`) rests on `AliasHeap` rather than on shallow `mut` exclusivity. The trade-off is deliberate: zero lifetime annotations and ordinary aliased object graphs, at the cost of allowing aliased `mut` updates like `swap(p.a, p.b)` on `Pair(x, x)` and coarser returned-borrow locking.
4. **`BIP027`'s `ModalKindTable.Axis` (`CONTENTION`/`PORTABILITY`) vs. `BIP043`'s `Send`/`Sync`:**
   [`ModalKindTable.java`](../../../babble-core/src/main/java/org/babblelang/analysis/types/ModalKindTable.java) (`BIP027-I5`) provides two OxCaml-inspired internal modal axes — `CONTENTION` (safe shared reads) and `PORTABILITY` (safe cross-thread transfer) — while [`BIP043`](../04-implemented/bip043_parallelism.md) exposes thread-safety at the surface as two Rust-inspired structural marker interfaces (`Send` and `Sync`, settled in `BIP043-D10`). As §7.2 shows, these are **not competing mechanisms**: `ModalKindTable` is the exact Layer 1 engine that implements `BIP043`'s Layer 2 structural traits.

---

## 7. How `BIP043` (Parallelism) Extends the Three Hierarchies

> **Status note (2026-12-06):** Implemented in [bip043_parallelism.md](../04-implemented/bip043_parallelism.md) (`BIP043-D1`–`D15` settled, `BIP043-I1`–`I6` landed) directly on `BIP053-I2`/`I3`'s 2×3 capability grid and `AliasHeap`, with Data-Race Freedom, `ModalKindTable` `Send`/`Sync`, and runtime chunking/cancellation invariants mechanically verified in Lean 4 (`formal/BabbleFormal/*.lean`, [`BIP046-I4`](../04-implemented/bip046_formal-verification-strategies.md)).

A primary goal of `BIP043` was to deliver data-race-free structured parallelism **without adding a fourth hierarchy and without adding a single new reference-capability keyword**.

```mermaid
flowchart TB
    subgraph H1["1. Data Types (+2 auto-derived erased marker interfaces)"]
        direction TB
        M_SEND["Send (BIP043-D10)\nLayer 1: ModalKindTable PORTABILITY"]
        M_SYNC["Sync (BIP043-D10)\nLayer 1: ModalKindTable CONTENTION + PORTABILITY"]
        T_INT2["Existing interface extends & BIP022 intersections\n(Hittable extends Send; world: shared Hittable & Sync; T: Sync)"]
        M_SEND --- T_INT2
        M_SYNC --- T_INT2
    end

    subgraph H2["2. Reference Capabilities (ZERO new keywords)"]
        direction TB
        R_SAME["Same 2x3 grid: {const, mut} x {unique, borrowed, shared}\n+ AliasHeap.isDeeplyUnique"]
        R_PAR["Structured parallelism reuses existing rules:\n• const shared T (with T <: Send) is automatically Sync!\n• Scoped const borrowed read of mut unique (stays mut unique after join)\n• Disjoint in-place mut of mut unique array/list (AliasHeap.isDeeplyUnique)\n• Disjoint move(unique) across parallel (...) siblings"]
        R_SAME --- R_PAR
    end

    subgraph H3["3. Function Effects (+1 orthogonal covariant flag)"]
        direction TB
        E_TS["@THREADSAFE (threadsafe)\n• Auto-inferred on pure-by-default fns\n• Opt-in on io / volatile / mut / Java axioms\n• Forwarded by fn calling f (BIP017)"]
        E_ALG2["Existing associative / commutative\nnow certify parallel.reduce"]
    end

    M_SEND -->|"required to move unique across threads\nor share const shared across threads"| R_PAR
    M_SYNC -->|"required to share mut shared across threads\n(e.g., AtomicInteger / ConcurrentHashMap)"| R_PAR
    E_TS -->|"fn is Send/Sync iff @THREADSAFE + Sync captures"| M_SYNC
    E_TS -->|"required on parallel (...) & std/parallel callbacks"| E_ALG2
```

### 7.1 Delta Added by `BIP043` Across All Three Hierarchies

|           Hierarchy           |                                        Core Baseline (§2–§6)                                         |                                                                                                                                                                                                                 Extension Delivered by `BIP043`                                                                                                                                                                                                                  |
|-------------------------------|------------------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **1. Data Types**             | Unified `Type` lattice (`nothing`..`any?`, `interface` / `A & B`, `enum`, `tuple`, `ModalKindTable`) | Adds two **built-in, auto-derived, erased TitleCase marker interfaces** (`Send` and `Sync`, `BIP043-D10`) inside the existing interface / `BIP022` intersection lattice. Pure Babble types derive them structurally; Java classes default `!Send, !Sync` until blessed via `axiom ...: class send [sync]`.                                                                                                                                                       |
| **2. Reference Capabilities** | `{const, mut}` × `{unique, borrowed, shared}` + `AliasHeap` + `BorrowLiveness`                       | **Zero new reference-capability keywords.** `const shared T` (with `T <: Send`) is automatically `Sync` (no `frozen` special cases); reuses `mut unique` + `const borrowed` for scoped read-only borrowing across structured joins, `mut unique` + `AliasHeap.isDeeplyUnique` for disjoint in-place mutation (`parallel.fill` / `mapInPlace` / `forEachMut`), and `move(...)` for disjoint sibling branches in `parallel (def a = e1; def b = e2) [then (...)]`. |
| **3. Function Effects**       | `Purity` (`nothrow`..`io`), `@TERMINATING`, 5 algebraic laws, `fn calling f`, `CallContract`         | Adds one covariant effect flag **`@THREADSAFE` (`threadsafe`)**: auto-inferred on pure-by-default Babble functions (when captures are `Sync` / `const shared Send` or disjoint moved `unique Send` and callees are `@THREADSAFE`), opt-in on `io`/`volatile`/`mut`/Java axioms, and forwarded by `fn calling f`. Existing `associative`/`commutative` certify `parallel.reduce`.                                                                                 |

### 7.2 Unifying `ModalKindTable.Axis` (`BIP027`) with `BIP043` (`Send` / `Sync`)

`BIP027` already built the Layer 1 mode-crossing engine needed by `BIP043` inside [`ModalKindTable.java`](../../../babble-core/src/main/java/org/babblelang/analysis/types/ModalKindTable.java):

|                  `BIP043` Surface Trait                  |                  `ModalKindTable` Layer 1 Equivalent                  |                                                                                                     Pure Babble Derivation                                                                                                     |                                        Java Interop (`axiom`)                                        |
|----------------------------------------------------------|-----------------------------------------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------|
| **`Send`** *(safe to move ownership across threads)*     | **`Axis.PORTABILITY`** *(crosses threads when exclusively owned)*     | Every field type crosses `PORTABILITY` (even if the class has `var` or `mut` fields, e.g. `Rng`, `mut list of int`)                                                                                                            | Conservative `false` unless `axiom ...: class send`                                                  |
| **`Sync`** *(safe to share concurrently across threads)* | **`Axis.CONTENTION` ∧ `Axis.PORTABILITY`** *(safe concurrent access)* | Deeply immutable (`record` or `def`-only `class`, `enum`, scalar) whose fields cross `CONTENTION ∧ PORTABILITY` — OR any **`const shared T`** where `T` crosses `PORTABILITY` *(with Java calls still checking `@THREADSAFE`)* | Conservative `false` unless `axiom ...: class send sync` (e.g. `AtomicInteger`, `ConcurrentHashMap`) |

Separating `PORTABILITY` (`Send`) from `CONTENTION` (`Sync`) in `ModalKindTable` handles the exact two Java-interop cases that pure immutability alone cannot express:
- **Thread-affine host objects** (`ThreadLocal`, lock guards): `!PORTABILITY` (`!Send`) — rejected from crossing threads even when `unique` or `const shared`.
- **Synchronized interior mutability** (`AtomicInteger`, `ConcurrentHashMap`): `PORTABILITY ∧ CONTENTION` (`Send & Sync`) — allowed to be shared across threads as `mut shared` and mutated concurrently via `axiom mut threadsafe` methods, even though they are *not* deeply immutable.

---

## 8. Placement Guide for Future BIPs

When designing a new language feature or static guarantee, use this decision table to place it in the right hierarchy (and avoid duplicating concepts across hierarchies):

|                                                       Question About the New Static Property                                                        |              Target Hierarchy               |                                                                       Compiler Home                                                                        |                                                                                                                      Examples                                                                                                                      |
|-----------------------------------------------------------------------------------------------------------------------------------------------------|---------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| Does it describe **what a value is** and must it **survive fields, collections, returns, and generics**?                                            | **Hierarchy 1 — Data Types**                | `Type`, `TypeAlgebra`, `TypeVariance`, `ModalKindTable`, `IntBounds`                                                                                       | `range of T` (`BIP031`), `A & B` (`BIP022`), `enum` / `enum of T` (`BIP056`), `tuple of (...)` & variadic packs (`BIP059`), `int(> 0)` (`BIP047-I6`–`I7`; Layer 1 `BIP047-I1`–`I5`), `tensor of (DType, ...)` (`BIP033`), `Send`/`Sync` (`BIP043`) |
| Does it describe **aliasing, lifetime/escape, or write permission of a specific binding, slot, or heap position**?                                  | **Hierarchy 2 — Reference Capabilities**    | `Capability`, `QualType`, `AliasHeap`, `BorrowLiveness`, `EffectEscapeRules`, `CapabilityVerifier`                                                         | 2×3 `{const, mut} × {unique, borrowed, shared}` (`BIP053-I3`), `move`, `freeze`, `LOCAL_FRESH`, local-class `borrowed` capture (`BIP053-D12`), scoped `unique` borrowing (`BIP043`), future object-private `unique` fields                         |
| Does it describe **what invoking a callable does** (side effects, non-determinism, exceptions, termination, thread-safety) or an **algebraic law**? | **Hierarchy 3 — Function Effects**          | `Effect`, `EffectSet`, `Purity`, `CallContract`, `CallTransfer`, `CallbackTransfer`, `SymbolicEffectSummary`, `AlgebraicVerifier`, `SizeChangeTermination` | `io`, `volatile`, `nothrow`, `@TERMINATING`, 5 algebraic laws, `fn calling f`, `BIP054` external contracts, `@THREADSAFE` (`BIP043`)                                                                                                               |
| Is it about **whether a variable/field name may be reassigned** (`=`), or an **optimizer-only barrier**?                                            | **Orthogonal discipline** *(outside all 3)* | `BlockScopes`, `FieldInitAnalysis`, `HirNameInitAnalysis`, `HirExpr.Literally`                                                                             | `def` vs. `var` (`BIP034`), definite single assignment in `init` (`BIP040`), `lazy def` / `scoped def` (`BIP018`), `literally (...)` (`BIP048`)                                                                                                    |
