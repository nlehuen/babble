# BIP053: Unified 2×3 Reference Capabilities, `AliasHeap`, Canonical `TypedTree`, and Declarative JDK Axioms

|                |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                              |
|----------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**        | 053                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                          |
| **Date**       | 2026-12-01                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   |
| **Status**     | Decided (`BIP053-D1`–`BIP053-D10` settled; `BIP053-I1`, `BIP053-P2`–`BIP053-P4` planned)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                     |
| **Depends on** | Function effects & ownership (`RM002`/`RM007`, [bip007_effects.md](bip007_effects.md)), static typing ([bip008_static-typing.md](bip008_static-typing.md)), pure-by-default effects (`RM008`, [bip016_consolidating-effect-annotations.md](bip016_consolidating-effect-annotations.md)), axioms & bytecode analysis ([bip019_refactoring-axioms.md](bip019_refactoring-axioms.md), [bip030_axiom-nullability-and-inferred-effects.md](bip030_axiom-nullability-and-inferred-effects.md)), compiler simplification ([bip036_compiler-simplification-and-god-class-splits.md](bip036_compiler-simplification-and-god-class-splits.md)), Babble hierarchies ([bip044_babble-hierarchies.md](bip044_babble-hierarchies.md)), and unified `CallContract` & formal effect-checker architecture (`RM032`, [bip052_unified-call-contract-and-effect-checker.md](bip052_unified-call-contract-and-effect-checker.md)) |
| **Scope**      | Four orthogonal structural upgrades that eliminate the recurring soundness debt exposed by `BIP032` Rounds 1–22: **(1)** declarative JDK axioms (`unordered`, `aliasesElements`), bytecode-inferred `throwsJavaError`, and `AxiomAnalyzer`/`AxiomData` AST isolation (`BIP036-P9`); **(2)** a unified 2×3 reference capability matrix `{const, mut} × {unique, @BORROWED, shared}` retiring `frozen`, `Bridge 3`, and `readOnlyNarrowedKeys`; **(3)** a finite-height `AliasHeap` points-to/region graph with sound strong field updates replacing flat `Reachability.Origin` + `PathKey`; and **(4)** a canonical, ANTLR-free structured `TypedTree` (`org.babblelang.analysis.typed`) unifying all five front-end analyzers and `HirBuilder`                                                                                                                                                               |

---

## 1. Executive Summary

### 1.1 Empirical Motivation: What `BIP032` Round 22 Revealed After `BIP052`

[`BIP052`](bip052_unified-call-contract-and-effect-checker.md) (`RM032`) eliminated an entire class of call-transfer, callback-forwarding, and closure-capture bugs by unifying Babble calls, Java calls, core collections, and SAM callbacks behind one ANTLR-free `CallContract` semilattice and a single 8-step `CallTransfer.apply(...)`.

Yet the very next adversarial campaign — **`BIP032` Round 22** (merged in PR #277 at `53e9698c`: 55 confirmed jailbreaks across all six surfaces, remediated and promoted into 8 `src/test/batest/soundness/` suites with `0` open jailbreaks) — exposed **four deeper structural fault lines** that sit *outside* `CallTransfer`:

1. **Hardcoded JDK knowledge leaking back into Java analysis code:** `JavaEffectResolver.unorderedHashKeyType` (expanded in PR #277 to 7 hardcoded hash containers: `HashSet`, `HashMap`, `Hashtable`, `ConcurrentHashMap`, `ConcurrentHashMap.KeySetView`, `IdentityHashMap`, and `WeakHashMap`), `JavaEffectResolver.isCollectionFactoryMethod`, `JavaCallLowering`'s hardcoded `Collections.nCopies` check populating PR #277's `CallContract.ReturnRecipe.Fresh.aliasesElements` flag, and `JavaCallLowering`'s hardcoded `Collections`/`Arrays`/`Collection`/`Map`/`Optional` `throwsJavaError` whitelist (also expanded in PR #277) all violate [`BIP019`](bip019_refactoring-axioms.md)'s core invariant (*every assumption about a Java class lives in `src/main/java/org/babblelang/axioms/` or bytecode analysis, never hardcoded in compiler Java*). Meanwhile `AxiomData.java` (1,977 LOC) still mixes ANTLR4 parsing with the AST-free axiom table (`BIP036-P9`).
2. **A split immutability model (`frozen T` in Hierarchy 1 vs. `@CONST`/`@BORROWED`/`shared`/`unique` in Hierarchy 2):** Because `frozen T` lived as a separate data-type wrapper (`Type.Frozen`) while mutable references defaulted to `mut`-capable values in fields, collections, returns, and narrowed `any` branches, closing PR #277's type/ownership escapes required fragile cross-hierarchy patches: `Bridge 3` return-through-borrow smuggling gates (`frozen T` → `@CONST @BORROWED` → unfrozen return), `EffectEscapeRules.containsFrozen`, `JavaMethod`/`Optional.orElse` `frozen`-preservation fixes, `TypeVariance` mutable-callback covariance rejection on borrowed generic interfaces, `MatchTyper` invariant generic record union destructuring, and a flow-sensitive `readOnlyNarrowedKeys` side-table in `EffectFlowState` (added in PR #277) to stop raw `is` / `if x is array of string?` from laundering erased types into writable aliases.
3. **A flat, 12-field `Reachability.Origin` + `PathKey` alias abstraction:** `Reachability.java` (1,253 LOC) approximates heap graphs with a flat product of 12 fields (`Provenance self`, `Provenance elements`, `boolean shallow`, `directKeys`, `elementKeys`, `CaptureInfo`, depth-$k$ `PathKey` strings, and `fieldPaths` / `indexedElements`). Closing PR #277's ownership escapes required adding `Origin.withElementPaths`, `fieldPaths` `ANY_FIELD` propagation for multi-hop field stores, a stricter `deriveIndexed` guard, and `EffectFlowState.loopBreakEnvs`/`loopContinueEnvs` for moved `unique` variables across `continue` back-edges — yet flat provenance still cannot represent arbitrary multi-hop aliasing (`a.b.c`) or **strong updates** (`p.a = b; p.a = Box(4); swap(p.a, b)`).
4. **Multiple parallel walkers over raw ANTLR4 parse trees:** Even after PR #277 split `ScpAstExtractor.java` (1,009 LOC) out of `EffectAstExtractors.java` (1,094 LOC, now algebraic extraction only — finishing `BIP036-P6`'s file split), **five** distinct front-end analyzers (`FieldInitAnalysis` 1,473 LOC; `EffectCallGraph` 277 LOC; `EffectBodyWalker` 1,620 LOC plus its 5 ANTLR-walking helpers `InitEffectAnalyzer` 964 LOC, `MatchEffectAnalyzer` 677 LOC, `OperatorAndLoopEffectAnalyzer` 878 LOC, `TryEffectAnalyzer` 339 LOC, `CollectionEffectAnalyzer` 1,007 LOC; `EffectAstExtractors` 1,094 LOC; and `ScpAstExtractor` 1,009 LOC) **plus** `HirBuilder` and its three lowerers (`HirBuilder` 1,211 + `HirDeclLowerer` 1,024 + `HirCallLowerer` 748 + `HirMatchLowerer` 264 = 3,247 LOC) all independently re-decode ANTLR4 `ParserRuleContext` trees, `TypingResults` side-maps, compound assignment `+=`, numeric widening, operator-method desugaring, default arguments, `for` iterable protocols, and spread arguments. Whenever one walker desugars a construct slightly differently from another, a `BIP032` parity or soundness escape appears.

### 1.2 Goals & Non-Goals

**Goals:**
- Retire every remaining hardcoded JDK class/method table in `JavaEffectResolver` and `JavaCallLowering` using declarative `curated.ba` axioms (`unordered`, `aliasesElements`) and bytecode-inferred `throwsJavaError`, while splitting `AxiomAnalyzer` out of `AxiomData` (`BIP053-I1`).
- Replace `frozen T`, `Bridge 3`, and `readOnlyNarrowedKeys` with one completely symmetric **2×3 reference capability matrix** `{const, mut} × {unique, @BORROWED, shared}` where `const` is the unmarked default everywhere except `unique T`, and `mut shared → const shared = ❌` guarantees deep immutability by construction (`BIP053-P2`).
- Replace flat `Reachability.Origin` + `PathKey` + `Provenance` with a finite-height **`AliasHeap`** points-to/region graph supporting sound strong field updates on non-summary singleton owned nodes (`BIP053-P3`).
- Introduce one canonical, ANTLR-free, structured **`TypedTree`** (`org.babblelang.analysis.typed`) emitted **directly** by `TypeChecker` as the output of each `TypingPass` — **unifying and retiring `TypingResults` and `TypedProgram`** — and migrate all five front-end analyzers **and** `HirBuilder` onto it, locking them ANTLR-free in `ArchitectureBoundaryTestCase` (`BIP053-P4`).

**Non-Goals:**
- Replacing ANTLR4 itself (remains [`BIP015`](bip015_down-with-the-ants.md); `BIP053-P4` shrinks `BIP015`'s parser-replacement blast radius to just `BlockScopes`, `TypeChecks`, `Resolver`, `TypeChecker`, `Formatter`, and `Interpreter`).
- Implementing multi-threaded parallelism (`BIP043`) or native Perceus RC (`BIP050`) — though `BIP053-P2` directly simplifies both (`const shared` subsumes `frozen` for `Sync`, and `const unique` preserves refcount-1 ownership for FBIP/Perceus reuse).
- Adding lifetime parameters (`'a`) to Babble's surface syntax — `@BORROWED` remains strictly frame-scoped and zero-annotation.

### 1.3 Target Front-End Architecture

```mermaid
flowchart TB
    SRC["Babble Source (.ba)"] --> PARSE["ANTLR4 Parse Tree\n(Parser + Formatter + Interpreter)"]
    AXIOM["src/main/java/org/babblelang/axioms/*.ba"] --> PARSE
    PARSE --> AA["AxiomAnalyzer\n(ANTLR tree -> AxiomData — BIP053-I1)"]
    AA --> AD["AxiomData\n(ANTLR-free — unordered, aliasesElements)"]
    BC["BytecodeEffectAnalyzer\n(+ inferred throwsJavaError — BIP053-I1)"] --> JCL["JavaEffectResolver + JavaCallLowering\n(zero hardcoded JDK tables)"]
    AD --> JCL

    PARSE --> FE["BlockScopes -> TypeChecks -> Resolver -> TypeChecker\n(2x3 Reference Capabilities — BIP053-P2;\ndirect TypedTree emission retiring TypingResults — BIP053-P4)"]
    FE -->|"direct TypingPass output\n(replaces TypingResults + TypedProgram)"| TT["Canonical Structured TypedTree\n(org.babblelang.analysis.typed — ANTLR-free)"]

    TT --> FIA["FieldInitAnalysis\n(ANTLR-free)"]
    TT --> ECG["EffectCallGraph\n(ANTLR-free)"]
    TT --> CEA["CoreEffectAnalyzer\n(AliasHeap + CallTransfer — BIP053-P3)"]
    TT --> ALG["AlgebraicTermExtractor + ScpTerminationExtractor\n(ANTLR-free)"]
    TT --> HB["HirBuilder / HirDeclLowerer / HirCallLowerer / HirMatchLowerer\n(ANTLR-free — BIP053-P4)"]

    JCL --> CEA
    CEA -->|"effect feedback\n(shape-gated)"| FE
    HB --> HIR["Unified Typed HIR -> -O0 / -O1 / -O2 -> JVM & Wasm 3.0"]
```

### 1.4 Settled Decisions (`BIP053-D1`–`BIP053-D10`)

|        ID        |   Pillar    |                                                                                                                                                                                                                                                                                                                        Decision Summary                                                                                                                                                                                                                                                                                                                         |
|------------------|-------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **`BIP053-D1`**  | `BIP053-I1` | Add `unordered` (`CLASS_WORD_ORDER`) and `aliasesElements` (`EFFECT_WORD_ORDER`) to `AxiomData` + `curated.ba`, retiring hardcoded collection/factory tables in `JavaEffectResolver` and `JavaCallLowering`; split `AxiomAnalyzer` out of `AxiomData` (`BIP036-P9`) and register `AxiomData` in `ANTLR_FREE_ANALYSIS_CORES`.                                                                                                                                                                                                                                                                                                                                    |
| **`BIP053-D2`**  | `BIP053-I1` | Infer `throwsJavaError` directly in `BytecodeEffectAnalyzer.Result` (no new axiom keyword), propagating across SCCs and defaulting unverified non-`nothrow` interface/abstract axioms to `throwsJavaError = true`.                                                                                                                                                                                                                                                                                                                                                                                                                                              |
| **`BIP053-D3`**  | `BIP053-P2` | Adopt a unified, orthogonal **2×3 reference capability matrix** `{const, mut} × {unique, @BORROWED, shared}` (`6` cells, `36`-cell assignment table); deeply immutable value types collapse all 6 cells via `ModalKindTable` mode crossing.                                                                                                                                                                                                                                                                                                                                                                                                                     |
| **`BIP053-D4`**  | `BIP053-P2` | Forbid **`mut shared → const shared` (`❌`)**. Because no live mutable alias can ever coexist with a `const unique` or `const shared` reference, `const shared` guarantees deep immutability and **retires `frozen` completely**.                                                                                                                                                                                                                                                                                                                                                                                                                                |
| **`BIP053-D5`**  | `BIP053-P2` | Retain **`const unique`** (sole-owned immutable reference) and give `freeze` the one-way signature `def freeze of T = fn (t: unique T): const unique T -> (move(t))` (`const unique → mut unique` is `❌`). `const unique` enables `FbipReusePass` / future `BIP050` Perceus reuse while linearly held, and implicitly promotes to `const shared` when aliased or stored.                                                                                                                                                                                                                                                                                        |
| **`BIP053-D6`**  | `BIP053-P2` | Uniform defaults with **zero `readonly` or `borrow` keywords**: `const` is unmarked everywhere *except* `unique T` (`mut unique T`; sole immutable owner writes `const unique T`). Parameters **and** return types default to **`@BORROWED`** (`fn (x: Box): Box` = `const @BORROWED → const @BORROWED`). Stored heap positions (fields, `list of T`, `array of T`, globals) cannot be `@BORROWED` and default to **`const shared`** (`def b: Box` / `list of Box` = `const shared Box`; mutable stored refs write `mut Box` / `list of mut Box`).                                                                                                              |
| **`BIP053-D7`**  | `BIP053-P2` | Erased narrowing (`if x is array of string?`, raw `is Box`, `match` equivalents) types the narrowed binding as **`const @BORROWED`** — readable, non-mutable, non-storable, and impossible to launder, retiring `readOnlyNarrowedKeys` and `Bridge 3` entirely.                                                                                                                                                                                                                                                                                                                                                                                                 |
| **`BIP053-D8`**  | `BIP053-P3` | Replace flat `Reachability.Origin` + `PathKey` + `Provenance` with a finite-height **`AliasHeap`** (`NodeId → HeapNode`) + `ValueRef(Set<NodeId>, boolean moved)` inside `EffectFlowState.FlowEnv`, with `UNIQUE`-gated `indexedElements` and `reachable(a, aShallow) ∩ reachable(b, bShallow)` exclusivity.                                                                                                                                                                                                                                                                                                                                                    |
| **`BIP053-D9`**  | `BIP053-P3` | Carry `boolean summary` on `HeapNode` (set `true` on loop back-edge merges) to enable **sound strong field updates** (`fields[f] = rhs.nodes`) on non-summary singleton `UNIQUE`/`LOCAL_FRESH` nodes, falling back to weak union (`∪=`) on `SHARED`, multi-node, or loop-summary nodes.                                                                                                                                                                                                                                                                                                                                                                         |
| **`BIP053-D10`** | `BIP053-P4` | Introduce canonical structured **`TypedTree`** (`org.babblelang.analysis.typed`) emitted **directly** by `TypeChecker` as the output of each `TypingPass` — unifying and retiring `TypingResults` and `TypedProgram` (no separate post-pass lowerer) — with structured `If`/`While`/`For`/`Match`/`Try` + explicit `LoopId` targets and one shared structured dataflow join helper. Migrate all five front-end analyzers (`FieldInitAnalysis`, `EffectCallGraph`, `CoreEffectAnalyzer` + helpers, `AlgebraicTermExtractor`, `ScpTerminationExtractor`) **and** `HirBuilder` onto `TypedTree`, locking all of them ANTLR-free in `ArchitectureBoundaryTestCase`. |

---

## 2. State of the Art

`BIP053` synthesizes four well-established compiler designs, adapting each to Babble's ergonomics (no lifetime annotations, pure-by-default effects, JVM + Wasm 3.0 parity):

|                                         Reference System                                         |                                                                                                                                                                Core Mechanism                                                                                                                                                                 |                                                                                                                                                                                                                                                                                       How `BIP053` Adapts It                                                                                                                                                                                                                                                                                       |
|--------------------------------------------------------------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Pony** (Clebsch et al., *Deny Capabilities for Safe, Fast Actors*, AGERE 2015)                 | 6 reference capabilities (`iso`, `val`, `ref`, `box`, `trn`, `tag`) formed by denying local/global read/write aliases; notably `ref` (mutable shared) **cannot** subtype `val` (immutable shared) because live mutable aliases would break `val`'s deep immutability, whereas both `ref` and `val` subtype `box` (read-only view).            | `BIP053-P2` adopts the exact algebraic heart of Pony's lattice while making it a transparent **2×3 orthogonal grid**: `mut unique` ≈ `iso`, `const unique` ≈ immutable `iso` (one-way frozen sole owner), `const shared` ≈ `val`, `mut shared` ≈ `ref`, `const @BORROWED` ≈ frame-scoped `box`, and `mut @BORROWED` ≈ frame-scoped exclusive `&mut`. Because `box` (`const @BORROWED`) is frame-scoped and non-storable, Babble needs no `trn`, no `tag`, and no `recover` blocks — while achieving Pony's exact `val` soundness (`mut shared → const shared = ❌`) with **zero `frozen` keyword**. |
| **Rust** (`THIR`, NLL/Polonius, `&T` vs. `&mut T`)                                               | Typed High-Level IR (`THIR`) sits between HIR type-checking and MIR/analysis, desugaring overloaded operators, method receivers, implicit coercions, and patterns once so exhaustiveness, borrow checking, and MIR building share one representation.                                                                                         | `BIP053-P4`'s **`TypedTree`** is Babble's `THIR`: it preserves structured control flow (`If`, `While`, `For`, `Match`, `Try` with explicit `LoopId` targets) rather than flattening to a CFG, because Babble's five analyzers and `HirBuilder` all operate naturally on structured trees. Unlike Rust, Babble's `@BORROWED` has no named lifetime parameters `'a`; frame-local borrows obey call-scoped return-through-borrow checked by `AliasHeap`.                                                                                                                                              |
| **OxCaml** (Lorenzen et al., *Oxidizing OCaml with Locality / Uniqueness / Modes*, 2024–2025)    | Modes (`local`/`global`, `unique`/`aliased`, `once`/`many`) with **mode crossing**: deeply immutable values freely cross locality and uniqueness boundaries without wrapper types.                                                                                                                                                            | Babble already has `ModalKindTable` (`BIP027-I5`). In `BIP053-P2`, deeply immutable types (9 core scalars, `null`, deep `record`s, stateless `object`s, `range of T`, `immutable` Java classes) cross all 6 cells of the 2×3 matrix automatically, so `int`, `string`, `Vec3`, and `AABB` never require `mut`, `shared`, or `unique` annotations in any position.                                                                                                                                                                                                                                  |
| **Shape Analysis & Points-To Graphs** (Sagiv, Reps & Wilhelm; Chase–Wegman–Zadeck summary nodes) | Abstract heap graphs distinguish **singleton concrete allocation sites** (`summary = false`, allowing sound **strong updates** `n.f := rhs`) from **summary nodes** (`summary = true` created across loop iterations or joins, requiring **weak updates** `n.f ∪= rhs`), guaranteeing finite lattice height when allocation sites are finite. | `BIP053-P3`'s **`AliasHeap`** uses finite syntactic allocation/parameter `NodeId`s plus `boolean summary` set on loop back-edge merges. That gives Babble exact field-level points-to precision, sound strong updates on fresh/unique local objects, and guaranteed loop fixed-point termination without unbounded path expansion.                                                                                                                                                                                                                                                                 |

---

## 3. Pillar 1 (`BIP053-I1`): Declarative JDK Axioms, Bytecode `throwsJavaError`, and `AxiomAnalyzer` Split

### 3.1 Problem Statement

`AxiomsTestCase` enforces that `BuiltinAxioms.EMPTY` with bytecode analysis disabled knows nothing about Java classes — yet four JDK assumptions were still hardcoded in Java analysis code to close `BIP032` escapes:

1. [`JavaEffectResolver.java`](../../src/main/java/org/babblelang/analysis/JavaEffectResolver.java) (`unorderedHashKeyType`, lines 468–510): hardcodes `HashSet`, `HashMap`, `Hashtable`, `ConcurrentHashMap`, `ConcurrentHashMap.KeySetView`, `IdentityHashMap`, and `WeakHashMap` (expanded in PR #277) to detect hash-iteration-order nondeterminism (`volatile`).
2. [`JavaEffectResolver.java`](../../src/main/java/org/babblelang/analysis/JavaEffectResolver.java) (`isCollectionFactoryMethod`, lines 770–792): hardcodes `List.of`/`copyOf`, `Set.of`/`copyOf`, `Map.of`/`copyOf`, `Arrays.asList`, and `Collections.nCopies`/`singleton*`/`empty*` so elements stored via static factory methods taint the returned collection's element provenance.
3. [`JavaCallLowering.java`](../../src/main/java/org/babblelang/analysis/JavaCallLowering.java) (lines 557–558): hardcodes `owner == Collections.class && "nCopies".equals(methodName)` to set the `CallContract.ReturnRecipe.Fresh.aliasesElements` flag added in PR #277.
4. [`JavaCallLowering.java`](../../src/main/java/org/babblelang/analysis/JavaCallLowering.java) (lines 333–342): hardcodes `Collections`, `Arrays`, `Collection`, `Map`, and `Optional` (expanded in PR #277) alongside `isInterface()`/`isAbstract()` to estimate whether a Java call may throw a `java.lang.Error` (which Babble `catch (e: exception)` does not intercept).

Simultaneously, [`AxiomData.java`](../../src/main/java/org/babblelang/analysis/AxiomData.java) (1,977 LOC) still embeds ANTLR4 parse-tree traversal alongside the immutable `AxiomTable` lookup model, blocking its admission to `ArchitectureBoundaryTestCase.ANTLR_FREE_ANALYSIS_CORES` (`BIP036-P9`).

### 3.2 `BIP053-D1`: `unordered`, `aliasesElements`, and `AxiomAnalyzer` Split

1. **Extract `AxiomAnalyzer.java` (completing `BIP036-P9`'s axiom split):**
   - Move all ANTLR4 `BabbleParser.*Context` walking, canonical word-order validation, and `.ba` axiom loading out of `AxiomData.java` into a package-private `AxiomAnalyzer.java` in `org.babblelang.analysis`.
   - `AxiomData.java` becomes **100% ANTLR-free** (~800 LOC), owning only the immutable data records (`ClassAxiom`, `MemberAxiom`, `AxiomTable`, `ReturnBound`, `CLASS_WORD_ORDER`, `EFFECT_WORD_ORDER`) and lookup queries.
   - Add `"AxiomData"` to `ArchitectureBoundaryTestCase.ANTLR_FREE_ANALYSIS_CORES`.
2. **Add `unordered` to `AxiomData.CLASS_WORD_ORDER`:**
   - Extend `CLASS_WORD_ORDER` to:

     ```java
     static final List<String> CLASS_WORD_ORDER =
             List.of("exact", "notnull", "immutable", "unordered");
     ```
   - Meaning: iterating this collection/map yields elements/keys in an implementation-defined hash/memory-address order that becomes `volatile` (non-deterministic) unless the element/key type has a deterministic `hashCode` (e.g., scalars, deep `record`s, `immutable` classes with deterministic hash).
   - Annotate `java.util.HashMap`, `java.util.HashSet`, `java.util.Hashtable`, `java.util.IdentityHashMap`, `java.util.WeakHashMap`, `java.util.concurrent.ConcurrentHashMap`, and `java.util.concurrent.ConcurrentHashMap.KeySetView` (and any other unordered JDK hash containers) with `unordered` in [`java/util/curated.ba`](../../src/main/java/org/babblelang/axioms/java/util/curated.ba) (and sibling package `curated.ba` files; `LinkedHashMap`/`LinkedHashSet` preserve insertion order and are *not* `unordered`).
   - Retire `JavaEffectResolver.unorderedHashKeyType`: query `axioms.classAxiom(cls).isUnordered()` (plus interface/supertype fallback for `java.util.Set`/`java.util.Map` when exact concrete class is unknown and not known-ordered like `SortedSet`/`SortedMap`/`LinkedHashSet`/`LinkedHashMap`).
3. **Add `aliasesElements` to `AxiomData.EFFECT_WORD_ORDER`:**
   - Extend `EFFECT_WORD_ORDER` (right alongside `view`, `shallow`, `storesCallback`, `fresh`) with `"aliasesElements"`, wiring it directly into `CallContract.ReturnRecipe.Fresh.aliasesElements` (already added to `CallContract` and `CallTransfer` in PR #277).
   - Meaning: the returned collection/array/container stores references to its non-scalar argument values as elements (so those argument origins enter the returned container's element set / `AliasHeap` element edges, and for `Collections.nCopies(n, x)` with $n \ge 2$ the element is aliased across multiple slots — preventing `unique` element extraction).
   - Annotate `List.of`/`copyOf`, `Set.of`/`copyOf`, `Map.of`/`copyOf`, `Arrays.asList`, `Collections.nCopies`, `Collections.singleton*`, and `Collections.unmodifiable*` in `java/util/curated.ba` with `aliasesElements` (and keep `emptyList`/`emptySet`/`emptyMap` as plain `fresh` with zero element arguments).
   - Delete `JavaEffectResolver.isCollectionFactoryMethod` and the hardcoded `Collections.nCopies` check in `JavaCallLowering` completely.
   - Extend `AxiomsTestCase` to verify both `unordered` and `aliasesElements` round-trip through `-axioms` formatting and respect `BuiltinAxioms.EMPTY`.

### 3.3 `BIP053-D2`: Bytecode-Inferred `throwsJavaError` (Zero New Axiom Keyword)

No new `throwsError` axiom keyword is added to `curated.ba`. Instead, `BytecodeEffectAnalyzer` infers `boolean throwsJavaError` directly on `BytecodeEffectAnalyzer.Result` (preserving PR #277's `PUTFIELD`/`AASTORE`/`ARETURN` escape fixes and `BuiltinAxioms`'s tier-7 concrete-superclass Liskov check):

- **Instruction rules inside `analyzeSingleMethod`:**
  - `ATHROW` whose abstract stack value has type assignable to `java.lang.Error` or bare `java.lang.Throwable` (not strictly `java.lang.Exception`) sets `throwsJavaError = true`.
  - Any `INVOKEINTERFACE`, `INVOKEDYNAMIC`, or non-final/non-private `INVOKEVIRTUAL` whose resolved target is open/polymorphic (cannot be closed to a single final/private bytecode body) sets `throwsJavaError = true` unless the declared signature is proven `nothrow` by a curated axiom.
  - Any `native` method without a curated `nothrow` axiom sets `throwsJavaError = true`.
  - Any static/special/final call to callee `M` propagates `M.throwsJavaError` (fixed-point union across recursive SCCs in `BytecodeEffectAnalyzer`'s existing Tarjan/worklist solver).
  - Note: bytecode instructions that throw standard `RuntimeException` subclasses (`NullPointerException`, `IndexOutOfBoundsException`, `ArithmeticException`, `ClassCastException`, `ArrayStoreException`) do **not** set `throwsJavaError` (they are `Exception`s, caught by Babble's `catch (e: exception)`). Only explicit `Error`/`Throwable` throws or unverified open virtual/interface dispatch (such as `Collection.add` / `Arrays.sort` calling user `Comparator` or `Object.hashCode` which might throw an `Error`) set `throwsJavaError`.
- **Curated axiom fallback (when no concrete bytecode body exists):**
  - If a curated axiom declares `nothrow`, `throwsJavaError = false`.
  - Otherwise, if the resolved owner is an interface or `abstract` method without bytecode proof, default `throwsJavaError = true`.
- **Deletion in `JavaCallLowering`:** Replace lines 333–342 (`Collections`/`Arrays`/`Collection`/`Map`/`Optional` whitelist) with simply `profile.throwsJavaError()`.

---

## 4. Pillar 2 (`BIP053-P2`): Unified 2×3 Reference Capability System

### 4.1 Why Retire `frozen`?

In Babble today ([`BIP044`](bip044_babble-hierarchies.md) §3–§6), deep immutability (`frozen T`) sits in **Hierarchy 1 (Data Types)** while ownership and mutability (`unique`, `shared`, `@BORROWED`, `@CONST`, `mut`) sit in **Hierarchy 2 (Reference Capabilities)**. That split creates four recurring friction points:

1. **Duplicate immutability vocabulary:** Users must reason about *both* `@CONST` ("I won't mutate this") *and* `frozen T` ("nobody can mutate this"), and annotate record fields with `frozen Sdf` (32 times in `examples/raytracer/` alone) even when immutability is what they want by default.
2. **Return-through-borrow smuggling (`Bridge 3`):** Because bare `Box` in a return position meant "mutable `Box`", lending `frozen Box` to `fn (b: Box): Box` would allow returning an unfrozen mutable `Box` unless blocked by an ad-hoc return-type gate (`Bridge 3`, `EffectEscapeRules.containsFrozen`).
3. **Erased narrowing side-tables (`readOnlyNarrowedKeys`):** Narrowing `x: any` via `if x is array of string?` cannot produce a `frozen` type (it may have live mutable aliases) and cannot produce a mutable type (writing would cause heap pollution via `array of string?` vs. `array of string`), forcing `EffectFlowState.readOnlyNarrowedKeys` as a third, flow-only read-only bit outside the type system.
4. **Mutable-by-default heap storage:** `def items: list of Box` and `def b: Box` silently allowed shared mutation, pushing Babble away from its pure-by-default philosophy (`BIP016`).

`BIP053-P2` eliminates all four problems at once with **one orthogonal 2×3 capability lattice**.

### 4.2 `BIP053-D3`, `BIP053-D4`, `BIP053-D5`: The 2×3 Capability Grid & Complete 36-Cell Assignment Matrix

Every reference type in Babble carries a capability `(Mutability, Ownership)` in:

$$\{\,\texttt{const},\; \texttt{mut}\,\} \;\times\; \{\,\texttt{unique},\; \texttt{@BORROWED},\; \texttt{shared}\,\}$$

|               Ownership \ Mutability               |                                                                                                   **`const`** *(`@CONST` — no writes through this ref)*                                                                                                    |                                                                                       **`mut`** *(`@MUTABLE` — writes allowed through this ref)*                                                                                       |
|----------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **`unique`** *(`@UNIQUE` — sole owner, linear)*    | **`const unique`** — **sole-owned & deeply immutable.** Zero other aliases exist (mutable or immutable). Eligible for `FbipReusePass` / `BIP050` Perceus in-place reuse while linearly held; implicitly promotes to `const shared` when aliased or stored. | **`mut unique`** *(written `unique T`)* — **sole-owned & mutable.** Zero other aliases exist. Mutable privately even inside a pure function (`BIP007-D6`). Can be frozen via `freeze(x) -> const unique T` or demoted to `mut shared`. |
| **`@BORROWED`** *(frame-local loan, non-storable)* | **`const @BORROWED`** *(written `T` in params/returns)* — **read-only call-scoped view.** Accepts *any* of the 6 capabilities safely (even `mut shared` or `mut unique`, because the borrow cannot escape or mutate).                                      | **`mut @BORROWED`** *(written `mut T` in params/returns)* — **exclusive call-scoped mutable borrow.** Static call-site exclusivity; cannot escape past the call.                                                                       |
| **`shared`** *(`@SHARED` — storable, may escape)*  | **`const shared`** *(written `T` in stored heap positions; `shared T` in params/returns)* — **deeply immutable shared reference.** Zero mutable aliases exist anywhere in the program (exact equivalent of Pony `val` and retired `frozen T`).             | **`mut shared`** *(written `mut T` in stored heap positions; `mut shared T` in params/returns)* — **aliased mutable reference.** Multiple mutable aliases may coexist; can never be forged into `const shared`.                        |

#### Complete 6×6 (36-Cell) Assignment Matrix (`Source → Target`)

Reading row = **source capability** (what the caller/expression produces), column = **target capability** (what the parameter, return slot, local, field, or collection slot expects):

|    Source \ Target    |                  `const unique`                   | `mut unique` (`unique T`) |                         `const @BORROWED`                         |                   `mut @BORROWED`                   |                  `const shared`                   |                  `mut shared`                   |
|-----------------------|---------------------------------------------------|---------------------------|-------------------------------------------------------------------|-----------------------------------------------------|---------------------------------------------------|-------------------------------------------------|
| **`const unique`**    | ✅ move                                            | ❌ *(freeze is one-way)*   | ✅ loan *(stays `const unique`)*                                   | ❌ *(immutable)*                                     | ✅ share *(consumes uniqueness → `const shared`)*  | ❌ *(immutable)*                                 |
| **`mut unique`**      | ✅ freeze/move *(consumes; yields `const unique`)* | ✅ move                    | ✅ loan *(stays `mut unique`)*                                     | ✅ exclusive loan *(stays `mut unique` if hermetic)* | ✅ freeze-share *(consumes → `const shared`)*      | ✅ demote *(consumes uniqueness → `mut shared`)* |
| **`const @BORROWED`** | ❌ *(not sole owner)*                              | ❌ *(not sole owner)*      | ✅ re-borrow *(same/inner frame)*                                  | ❌ *(immutable)*                                     | ❌ *(cannot escape frame)*                         | ❌ *(immutable & cannot escape)*                 |
| **`mut @BORROWED`**   | ❌ *(not sole owner)*                              | ❌ *(not sole owner)*      | ✅ read-only re-borrow *(temporarily frozen for callee)*           | ✅ exclusive re-borrow                               | ❌ *(cannot escape & has mut alias)*               | ❌ *(cannot escape frame)*                       |
| **`const shared`**    | ❌ *(aliased)*                                     | ❌ *(aliased & immutable)* | ✅ loan *(stays `const shared`)*                                   | ❌ *(immutable)*                                     | ✅ copy/share                                      | ❌ *(immutable)*                                 |
| **`mut shared`**      | ❌ *(aliased)*                                     | ❌ *(aliased)*             | ✅ read-only loan *(caller can't mutate concurrently during call)* | ✅ exclusive loan *(call-site exclusivity checked)*  | **❌ (LOAD-BEARING: live mutable aliases exist!)** | ✅ copy/share                                    |

#### Why This Matrix Is Sound (Deep-Immutability Induction Theorem)

**Invariant ($\mathcal{I}$):** *If any reference in the program has capability `const unique` or `const shared`, then no live `mut` reference (`mut unique`, `mut @BORROWED`, or `mut shared`) anywhere in the program reaches that object or any mutable object transitively reachable from it.*

**Proof by induction over the 36 cells:**
1. **Creation of `const unique`:** Only reachable from `const unique` (move, preserving sole ownership) or from `mut unique` (consuming the sole mutable handle via `freeze`/`move`, leaving zero live `mut` references). All transitively reachable fields of a `mut unique` graph are either deeply immutable or owned exclusively within that graph, so consuming the root extinguishes every mutable handle to the entire subgraph.
2. **Creation of `const shared`:** Only reachable from `const unique` (already satisfies $\mathcal{I}$), from `mut unique` (consumes the sole mutable handle, establishing $\mathcal{I}$), or from `const shared` (preserves $\mathcal{I}$). The critical cell **`mut shared → const shared = ❌`** (`BIP053-D4`) and **`mut @BORROWED → const shared = ❌`** make it impossible to forge `const shared` while a mutable alias exists.
3. **Elimination (reads & calls):** No `const` capability can convert to `mut` (`const * → mut * = ❌` across all 9 cells). A `const unique` or `const shared` reference may be lent to `const @BORROWED` (and even returned as `const @BORROWED`), which still permits zero writes and cannot escape into `mut shared` or `const shared`.
4. **Field reads through `const`:** Reading any field `x.f` through a `const` reference (`const unique`, `const shared`, or `const @BORROWED`) applies **viewpoint adaptation** (`const ▷ cap(f)`):
- Through `const unique` or `const shared`: if `f` is a `const` field (default!) or deeply immutable, `x.f` has `const shared` (or `const unique` if `x` is moved/destructured and `f` is `const unique`). If `f` was declared `mut` on a mutable `class` that was subsequently frozen (`mut unique → const unique`/`const shared`), reading `x.f` yields **`const shared`** — deep immutability propagates transitively into every field!
- Through `const @BORROWED`: reading `x.f` yields **`const @BORROWED`** (unless `f`'s own declared field capability is `const shared`, in which case `x.f` is already globally deeply immutable `const shared` and may freely escape!).

**Mode Crossing Collapse (`ModalKindTable`):**
If a Data Type `T` is **deeply immutable** (`ModalKindTable.isDeeplyImmutable(T)` — the 9 core scalars, `null`, `range of T`, stateless `object`s, `record`s whose fields are all deeply immutable, and `immutable` Java classes with deeply immutable type arguments), then **all 6 capability cells collapse to one equivalence class**: values of type `T` are freely copied, returned, stored in `const shared` fields, or passed to `const @BORROWED` / `shared` slots without ever requiring capability annotations or moving. *(Writing `mut int` or `unique string` remains a clean diagnostic or no-op warning, matching today's `BIP007` rules.)*

#### `freeze` Signature (`BIP053-D5`)

```babble
def freeze of T = fn (t: unique T): const unique T -> ( move(t) )
```

- `freeze(x)` consumes a `unique T` (`mut unique T`) and returns `const unique T`.
- Because `const unique → mut unique` is ❌, freezing is strictly **one-way**.
- While held linearly as `const unique T`, the value retains sole ownership (refcount 1): `FbipReusePass` (`BIP014-I4`) and future `BIP050` Perceus RC can reuse its memory allocation in place on destructive updates/rebuilds (`const unique` → allocate replacement record of same shape) or deallocate deterministically with zero refcount traffic.
- The moment a `const unique T` is copied into a second binding, stored in a field/collection, or returned as `: shared T`, it **implicitly promotes `const unique T → const shared T`** (exact cell in the matrix above) with zero runtime cost.
- A `record` holding `const unique` fields is deeply immutable **and** uniquely owned (moving the record moves ownership of its fields).

### 4.3 `BIP053-D6`: Uniform Surface Syntax & Position Defaults (Zero `readonly` or `borrow` Keywords)

`BIP053-P2` introduces **only one new type-capability modifier keyword — `const`** (pure-`SLL` in `Babble.g4`, valid in `memberName` so existing `.const` members still parse) — and **retires the `frozen` keyword completely** (net keyword delta: `0`). Neither `readonly` nor `borrow` exists in surface syntax.

#### Grammar Summary (`Babble.g4`)

- Parameter & type capability prefix grammar (pure `SLL`, LL(1)/LL(2)):
  - `[const | mut] [unique | shared] Type` (canonical formatted order: `mut` / `const` before `unique` / `shared`, e.g., `const unique T`, `mut shared T`; `unique T` is canonical shorthand for `mut unique T`, and `mut unique T` is formatted to `unique T` or rejected as redundant per `Babblefmt`).
  - `frozen` is removed from `typeAtom` and lexer keywords (`FROZEN` deleted).
  - Receiver modifiers on `fn`: `fn [mut] [shared]` (unchanged: default receiver is `const @BORROWED`; `fn mut` = `mut @BORROWED`; `fn shared` = `const shared`; `fn mut shared` = `mut shared`).
  - Return capability on `fn`: `: [const | mut] [unique | shared] ReturnType`.

#### Complete Position Defaults Table

|                                                                    Position                                                                    |                                                       Bare `T`                                                        |                                `mut T`                                 |                  `shared T`                   |                 `mut shared T`                  |                          `unique T`                          |                  `const unique T`                   |
|------------------------------------------------------------------------------------------------------------------------------------------------|-----------------------------------------------------------------------------------------------------------------------|------------------------------------------------------------------------|-----------------------------------------------|-------------------------------------------------|--------------------------------------------------------------|-----------------------------------------------------|
| **Function / method parameter**                                                                                                                | `const @BORROWED T`                                                                                                   | `mut @BORROWED T`                                                      | `const shared T`                              | `mut shared T`                                  | `mut unique T`                                               | `const unique T`                                    |
| **Function / method return type**                                                                                                              | `const @BORROWED T`                                                                                                   | `mut @BORROWED T`                                                      | `const shared T`                              | `mut shared T`                                  | `mut unique T`                                               | `const unique T`                                    |
| **Stored heap position** *(class/record field `def f: T` / `var f: T`, `list of T`, `array of T`, `set of T`, `map of (K, V)`, module global)* | **`const shared T`** *(cannot be `@BORROWED`)*                                                                        | **`mut shared T`**                                                     | `const shared T` *(redundant `shared`)*       | `mut shared T` *(redundant `shared`)*           | `mut unique T` *(owned field; moving out consumes/replaces)* | `const unique T` *(owned immutable field)*          |
| **Local binding** (`def x = expr` / `var x = expr`)                                                                                            | **Inferred from RHS** *(e.g. `Box(1)` → `mut unique Box`; `freeze(b)` → `const unique Box`; `param` → `param`'s cap)* | Explicit `def x: mut T` = `mut @BORROWED` or `mut shared` matching RHS | Explicit `def x: shared T` = `const shared T` | Explicit `def x: mut shared T` = `mut shared T` | Explicit `def x: unique T` = `mut unique T`                  | Explicit `def x: const unique T` = `const unique T` |
| **Erased narrowing (`BIP053-D7`)** (`if x is array of string?`, `if x is Box` from `any`)                                                      | **`const @BORROWED`** *(never mutable, never storable)*                                                               | —                                                                      | —                                             | —                                               | —                                                            | —                                                   |

#### Generic Container Capabilities (Outer vs. Element Capability)

Because the 2×3 capability attaches to every reference type position orthogonally, container mutability and element mutability compose cleanly:

- `list of Box` (in a field/return/local) → container capability × element capability:
  - Field `def xs: list of Box` = `const shared (list of (const shared Box))` — an immutable list of immutable `Box`es.
  - Field `def xs: mut list of Box` = `mut shared (list of (const shared Box))` — a mutable list (can `.add`/`.clear`) whose elements are deeply immutable `Box`es (exact pattern of Argon's `HittableList`!).
  - Field `def xs: mut list of mut Box` = `mut shared (list of (mut shared Box))` — a mutable list of mutable `Box`es.
  - Param `fn (xs: list of Box)` = `const @BORROWED (list of (const @BORROWED Box))` — accepts *any* `list of Box`, `mut list of Box`, `mut list of mut Box`, or `unique list of mut Box` for read-only traversal, and is **covariant** in `Box` (`list of Dog <: list of Animal`)!
  - Param `fn (mut xs: list of mut Box)` = `mut @BORROWED (list of (mut shared Box))` — invariant in element type (prevents heap pollution).

#### Return-Through-Borrow Rule (Retiring `Bridge 3`)

When a function has a `@BORROWED` return type (`: Box` = `: const @BORROWED Box`, or `: mut Box` = `: mut @BORROWED Box`):
- **Inside the callee:** The returned expression may alias a `@BORROWED` parameter or `this` (or a `shared`/`unique` value, via the matrix), **never** a dangling/impossible state (Babble is GC'd/RC'd so there is no stack dangling; `@BORROWED` strictly governs *aliasing and escape*).
- **At the call site:** The returned value's `AliasHeap` origin is derived from the `CallContract`'s `ReturnRecipe` (joining the actual argument/receiver nodes that can flow to the return) and its static capability is **`const @BORROWED`** (or **`mut @BORROWED`**):
- If the caller tries to store that returned `const @BORROWED Box` into a field, collection, or `: shared Box` return → **rejected statically by the 36-cell matrix** (`const @BORROWED → const shared = ❌`, `const @BORROWED → mut shared = ❌`).
- If the caller tries to mutate that returned `const @BORROWED Box` → **rejected statically by the 36-cell matrix** (`const @BORROWED → mut * = ❌`).
- If the caller only passes it to another `const @BORROWED` function or reads a deeply immutable field (`get(b).value: int`) → **allowed!**
- **Consequence:** `Bridge 3`'s return-through-borrow smuggling gate (`EffectEscapeRules.containsFrozen`, `JavaCallLowering.frozenBorrowRecv`) disappears completely. Calling `unwrap(fb)` on a `const shared Box` returns `const @BORROWED Box` — it can never be mutated or laundered!

### 4.4 `BIP053-D7`: Erased Narrowing Yields `const @BORROWED`

When narrowing `x: any` (or a union containing `any` / an interface) with a runtime-erased mutable type test:
- `if x is array of string? then ( ... )` (remember JVM arrays are covariant at runtime: an `array of string` passes `is array of string?`, so mutating `x.set(0, null)` would throw `ArrayStoreException` / pollute heap).
- `if x is Box then ( ... )` where `x: any` could have been upcast from a `const shared Box` (remember `const`/`mut` is erased at runtime).
- Equivalent `match x case def a: array of string? then (...)` arms.

Under `BIP053-D7`, **the narrowed binding `x` is typed directly as `const @BORROWED T`** inside the branch:
- Reading elements/fields (`x.get(0)`, `x.size()`, `x.val`) works naturally.
- Mutating (`x.set(0, null)`, `x.val = 9`) fails directly via `const @BORROWED` (cannot mutate `const`).
- Escaping/storing (`field = x`, returning as `: shared T` or `: mut shared T`) fails directly via `const @BORROWED` (`const @BORROWED → * shared = ❌`).
- Returning as `: T` (`const @BORROWED T`) is sound because the caller still receives `const @BORROWED T`!
- **`EffectFlowState.readOnlyNarrowedKeys` is deleted completely.**

*(Note on `any`: because `const shared T` and `mut shared T` can both upcast to `const @BORROWED any` when read-only, while stored `any` fields default to `const shared any`, a `mut shared Box` **cannot** silently widen to `const shared any` (`mut shared → const shared = ❌`) — it widens to `mut shared any`! Thus `any` itself obeys the exact same 2×3 matrix with zero special `frozen any` parallel top lattice!)*

### 4.5 Worked Babble Examples

#### Example 1 — Identity Functions (`id` and `idMut`)

```babble
;; Read-only borrowed identity: works on ANY capability (const unique, unique, const shared, mut shared, borrowed)
def id of T = fn (x: T): T -> ( x )

;; Caller:
def u = Box(1)                    ;; unique Box (= mut unique Box)
def v = id(u)                     ;; const @BORROWED Box (aliases u; u remains usable after v's last use)
;; v.val = 2                      ;; ERROR: cannot mutate const @BORROWED Box
;; def s: shared Box = v          ;; ERROR: cannot assign const @BORROWED Box to const shared Box

;; Storable immutable identity: works on const shared, const unique, or unique (consumed via freeze-share)
def idShared of T = fn (shared x: T): shared T -> ( x )

;; Mutable borrowed identity: preserves mutability within frame, enforces exclusivity
def idMut of T = fn (mut x: T): mut T -> ( x )

;; Value-type mode crossing: for deeply immutable T (int, Vec3), bare `id(42)` returns `int` freely storable anywhere!
def n: int = id(42)               ;; OK: int crosses all 6 capability cells
```

#### Example 2 — `Holder` Getters & `list.get`

```babble
def Holder = class (
    def fixed: Box                ;; stored default: const shared Box (deeply immutable!)
    var current: mut Box          ;; stored explicit mutable: mut shared Box
) (
    ;; Returns const shared Box (freely storable by callers — `fixed` is globally immutable!)
    def getFixed = fn (): shared Box -> ( this.fixed )

    ;; Returns const @BORROWED Box (safe read-only loan of `current`; caller cannot mutate or store!)
    def peekCurrent = fn (): Box -> ( this.current )

    ;; Returns mut @BORROWED Box (requires `fn mut`; caller gets exclusive mutable borrow tied to `this`)
    def editCurrent = fn mut (): mut Box -> ( this.current )
)

;; Core list.get signature:
;; On `const @BORROWED list of T` (default): `get(i: int): T` -> returns `const @BORROWED T`
;;   (or `const shared T` when the list's element capability is `const shared`!)
;; On `mut list of mut T`: `get(i: int): mut T` (borrowed from list) or `mut shared T` (stored element)
```

#### Example 3 — `freeze`, `const unique` Reuse, and `record` Deep Immutability

```babble
def buildScene = fn (): const unique list of int -> (
    def xs = list of int ()       ;; unique list of int (= mut unique)
    xs.add(1)
    xs.add(2)
    freeze(xs)                    ;; consumes xs -> const unique list of int (refcount 1, deeply immutable)
)

def s1: const unique list of int = buildScene()
;; s1 is eligible for FBIP / BIP050 Perceus in-place reuse while linearly held!
def s2: shared list of int = s1   ;; implicit promotion: const unique -> const shared (zero runtime cost)
def s3: shared list of int = s2   ;; freely shared, zero mutable aliases anywhere
```

#### Example 4 — `BIP043` (`Send` / `Sync`) Simplification

With `frozen` retired:
- `const shared T` (where `T <: Send`, i.e., `ModalKindTable.PORTABILITY`) is **automatically `Sync`** (zero mutable aliases exist, safe to share across threads with zero synchronization).
- `mut unique T` (where `T <: Send`) can be moved across `parallel (...)` branches or lent as scoped `const @BORROWED T` across a structured join.
- `mut shared T` is `!Sync` unless backed by synchronized interior mutability (`AtomicInteger`, `ConcurrentHashMap`).
- Hierarchy 1 no longer has a parallel `frozen any` sub-lattice, making `BIP044`'s Data Type lattice a single unified bounded lattice from `nothing` to `any?`.

### 4.6 Breaking-Change Migration Guide & Empirical Codebase Audit

Making stored positions default to `const shared` and retiring `frozen` is a deliberate breaking change for existing mutable-class code. An automated audit of the repository quantifies the exact migration footprint:

|               Codebase Area                |                                                                                                                                                                   Current Usage (`master`, post-PR #277)                                                                                                                                                                   |                                                                                                                                                                                                            Migration Action in `BIP053-P2`                                                                                                                                                                                                            |
|--------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **`examples/raytracer/`** (29 `.ba` files) | **`32` occurrences of `frozen`** across 5 files (`sdf_ops.ba`: 20, `triceratops.ba`: 8, `sdf_cube.ba`: 2, `aabb.ba`: 1, `raymarched_sdf.ba`: 1); `0` calls to `freeze()`; `14` `class`es (`HittableList`, `BVHNode`, `Rng`, `Camera`, `Sphere`, `Quad`, `Box`, `Ellipsoid`, `RoundCone`, `SculptedLobe`, `Translate`, `RotateY`, `PpmSink`, `CanvasSink`); `38` `record`s. | **Net simplification!** All **32 `frozen` annotations are deleted** (`record (a: frozen Sdf, b: frozen Sdf)` → `record (a: Sdf, b: Sdf)` because stored fields default to `const shared`!). Only a handful of mutable collection fields (`HittableList.items: mut list of Hittable`) and mutable local annotations (`Rng.forRow`: `def rng = this(...)` instead of `def rng: Rng`) update. Byte-identical `scene.ppm` verified across JVM + Wasm 3.0. |
| **`src/main/java/org/babblelang/axioms/`** | **`7` occurrences of `frozen`** across 1 file (`curated.ba` / `builtins.ba`).                                                                                                                                                                                                                                                                                              | Replace `frozen` in `builtins.ba` (`freeze`) with `fn (t: unique T): const unique T`, and update collection/Java return axioms (`shared` / `mut` where storable/mutable).                                                                                                                                                                                                                                                                             |
| **`src/test/batest/`**                     | **`378` occurrences of `frozen`** across 48 `.batest.md` files, plus mutable-class field/collection specs.                                                                                                                                                                                                                                                                 | Mechanical migration pass per suite: (1) `frozen T` → `T` in fields/collections and `shared T` in params/returns; (2) mutable stored fields/collections (`def b: Box`, `list of Box` mutated via `.val =`) → `mut Box` / `mut list of mut Box`; (3) add dedicated `src/test/batest/capabilities/` suite exhaustively testing all **36 cells** of the capability matrix plus erased narrowing, `const unique`, and viewpoint adaptation.               |

---

## 5. Pillar 3 (`BIP053-P3`): `AliasHeap` Points-To / Region Graph with Strong Updates

### 5.1 Why Replace `Reachability.Origin` + `PathKey`?

Today [`Reachability.java`](../../src/main/java/org/babblelang/analysis/Reachability.java) (1,253 LOC) represents every expression's alias state as a flat 12-field `Origin` record (`Provenance self`, `Provenance elements`, `boolean shallow`, `boolean unique`, `boolean moved`, `Set<PathKey> directKeys`, `Set<PathKey> elementKeys`, `Map<String, Set<PathKey>> fieldPaths`, `CaptureInfo captures`, ...). PR #277 had to layer `Origin.withElementPaths`, `fieldPaths` `ANY_FIELD` propagation, and a stricter `deriveIndexed` guard onto this flat structure. That encoding breaks down in three recurring ways:

1. **No multi-hop heap structure:** Storing `b` into `a.x` and reading `a.x.y` collapses `directKeys` and `fieldPaths` into bounded-depth strings (`k = 3`) or wildcard `ANY_FIELD` summaries, losing which object owns which field when aliases merge across branches.
2. **No sound strong updates:** Writing `p.a = b; p.a = Box(4); swap(p.a, b)` cannot forget that `p.a` previously pointed to `b`, because flat provenance only unions (`|=`) into `p`'s field summary.
3. **Ad-hoc side-tables:** `fieldPaths`, `elementPaths`, and `CaptureInfo` were bolted onto `Origin`, duplicating graph edges inside every value copy rather than sharing one immutable/copy-on-write heap inside `EffectFlowState.FlowEnv` (while loop `break`/`continue` moved-`unique` tracking required adding `loopBreakEnvs`/`loopContinueEnvs` in PR #277, absorbed into `StructuredFlow<S>` in `BIP053-P4`).

### 5.2 `BIP053-D8` & `BIP053-D9`: `AliasHeap` Data Model

`AliasHeap` replaces `Reachability.Origin`, `PathKey`, and `Provenance` inside `EffectFlowState.FlowEnv` (100% ANTLR-free, 100% reflection-free, package-private in `org.babblelang.analysis`):

```mermaid
flowchart LR
    subgraph ENV["EffectFlowState.FlowEnv"]
        V1["local p -> ValueRef({Alloc#1}, moved=false)"]
        V2["local b -> ValueRef({Param#0}, moved=false)"]
        V3["local cb -> ValueRef({Clos#2}, moved=false)"]
    end

    subgraph HEAP["AliasHeap (NodeId -> HeapNode)"]
        N1["Alloc#1\nOwnership.UNIQUE\nsummary=false"]
        N2["Param#0\nOwnership.SHARED\nsummary=false"]
        N3["Alloc#3\nOwnership.UNIQUE\nsummary=false"]
        N4["Clos#2\nOwnership.LOCAL_FRESH\nCaptureInfo({Param#0, mut=false})"]
        EXT["EXTERNAL\nOwnership.SHARED\nsummary=true"]
    end

    V1 --> N1
    V2 --> N2
    V3 --> N4
    N1 -->|"field 'a'\n(strong update!)"| N3
    N1 -->|"elements (*)"| N2
    N4 -.->|"captures"| N2
    N2 -->|"wildcard (*)"| EXT
```

#### Exact Java 21 Record Definitions

```java
sealed interface NodeId {
    record Param(int index) implements NodeId {}
    record This() implements NodeId {}
    record External() implements NodeId {}              // globals, static fields, unknown heap
    record AllocSite(int typedNodeId) implements NodeId {} // syntactic new/record/collection/closure site
}

enum Ownership {
    /** Deeply sole-owned subgraph (fresh alloc or `unique` param; may be frozen or returned `: unique`). */
    UNIQUE,
    /** Fresh local outer shell holding non-unique elements (replaces `Origin.shallow`). */
    LOCAL_FRESH,
    /** Potentially aliased / external / escaped object. */
    SHARED
}

record HeapNode(
        NodeId id,
        Ownership ownership,
        boolean summary,                              // true after loop back-edge merge (disables strong updates)
        Map<String, Set<NodeId>> fields,              // exact field edges (f -> targets)
        Set<NodeId> wildcardFields,                   // unknown/dynamic field edges ("*")
        Set<NodeId> elements,                         // container/array element edges
        Map<Integer, Set<NodeId>> indexedElements,    // constant-index tracking (populated ONLY when UNIQUE & !summary)
        CaptureInfo captures                          // nullable; non-null on closure / bound-method nodes
) {
    /** True iff strong field updates (replacing fields[f]) are sound on this node. */
    boolean allowsStrongUpdate() {
        return !summary && (ownership == Ownership.UNIQUE || ownership == Ownership.LOCAL_FRESH);
    }
}

record ValueRef(Set<NodeId> nodes, boolean moved) {
    static final ValueRef EMPTY = new ValueRef(Set.of(), false);
    static final ValueRef MOVED = new ValueRef(Set.of(), true);
}

record AliasHeap(Map<NodeId, HeapNode> nodes) { ... }
```

### 5.3 Formal Transfer Rules & Sound Strong Updates

Let $H$ be the current `AliasHeap` and $r = \text{ValueRef}(S, m)$ be a value reference.

1. **Allocation (`new C(...)`, `Record(...)`, `list()`, `array of T`, closure):**
   - Create/obtain `NodeId.AllocSite(expr.nodeId())`.
   - If the `AllocSite` already exists in $H$ (because we are inside a loop body), mark that node **`summary = true`** and join into it (weak update); otherwise insert a fresh node with `summary = false` and `Ownership.UNIQUE` (or `LOCAL_FRESH` if initialized with non-unique elements/captures).
   - Initial parameter bindings seed `NodeId.Param(i)` with `UNIQUE` (if `unique` param) or `SHARED` (if `@BORROWED` or `shared`), `summary = false`, and a wildcard edge to itself or `External` for unknown pre-existing fields.
2. **Field read `readField(H, base, fieldName)`:**
   - Returns $\bigcup_{n \in \text{base.nodes}} \big(H[n].\text{fields}[f] \cup H[n].\text{wildcardFields}\big)$.
   - If a `SHARED` parameter/external node has no explicit entry for `fieldName`, lazily materialize/return a deterministic projection edge (or `External` for `External`, `Param(i)`-derived projection for `Param(i)` so `p.a` and `p.b` remain disjoint for exclusivity!). Specifically: `NodeId.FieldProj(NodeId root, String field, int depth)` bounded to $k \le 3$ (collapsing to `root`'s wildcard beyond depth 3) preserves today's exact `p.a` vs. `p.b` disjointness on parameter objects without needing string `PathKey`s!
3. **Indexed element read `readIndexed(H, base, constIndex)`:**
   - If `base.nodes` is a singleton `{n}` with `H[n].ownership == UNIQUE && !H[n].summary` and `H[n].indexedElements.containsKey(constIndex)`, return `H[n].indexedElements.get(constIndex)` (enabling disjoint `xs.get(0)` vs. `xs.get(1)` on unique local lists/arrays).
   - Otherwise return $\bigcup_{n \in \text{base.nodes}} H[n].\text{elements}$.
4. **Field write `writeField(H, base, fieldName, rhs)` (`BIP053-D9`):**
   - **Strong update:** If `base.nodes` is a **singleton `{n}`** AND **`H[n].allowsStrongUpdate()`** (`!summary && ownership ∈ {UNIQUE, LOCAL_FRESH}`):
     - **Replace** `H[n].fields[fieldName] = rhs.nodes` (forgetting stale prior targets!).
     - Update `H[n].ownership`: if every node reachable from `rhs.nodes` is `UNIQUE` (and moved) or deeply immutable, `n` stays `UNIQUE`; otherwise `n` demotes to `LOCAL_FRESH` (its shell is still unescaped, its fields now reach non-unique state).
   - **Weak update (fallback):** If `|base.nodes| > 1` OR `H[n].summary` OR `H[n].ownership == SHARED`:
     - **Union** `H[n].fields[fieldName] ∪= rhs.nodes` for every $n \in \text{base.nodes}$.
     - If any $n \in \text{base.nodes}$ is `SHARED`, mark every node reachable from `rhs.nodes` as escaped (`demoteToShared`).
5. **Element write `writeElement(H, base, optConstIndex, rhs)`:**
   - Always unions `H[n].elements ∪= rhs.nodes` (unless exact singleton `UNIQUE && !summary` with constant index updating `indexedElements[idx] = rhs.nodes`, while keeping `elements` as the union of all known slots).
   - Clears `indexedElements` immediately whenever a node demotes out of `UNIQUE` or becomes `summary = true` (`UNIQUE`-gated invariant).
6. **Branch join `join(H1, H2)` & loop back-edge widen `widen(H_prev, H_next)`:**
   - Pointwise join on `NodeId`: `ownership = meet(o1, o2)` (`UNIQUE > LOCAL_FRESH > SHARED`), `summary = s1 || s2`, pointwise set union on `fields`, `wildcardFields`, `elements`, `indexedElements` (intersected/dropped if `ownership != UNIQUE || summary`), and `CaptureInfo.merge`.
   - On a **loop back-edge** (`widen`), any `AllocSite` allocated inside the loop body that changed between iterations has **`summary = true`** set immediately, preventing oscillation and enforcing weak updates across iterations.
7. **Reachability, Exclusivity & Provenance:**
   - `reachable(H, roots, shallow)`: standard BFS/DFS over `H` starting at `roots` (if `shallow == true`, returns `roots` directly without traversing `fields`/`elements`; if `shallow == false`, traverses `fields`, `wildcardFields`, `elements`, and `captures`).
   - `staticallyAliases(H, a, aShallow, b, bShallow)`: true iff `reachable(H, a.nodes, aShallow) ∩ reachable(H, b.nodes, bShallow) ≠ ∅`.
   - `provenance(H, r)`: read directly off `reachable(H, r.nodes, false)` — `params = { i | Param(i) ∈ R }`, `aliasesThis = This ∈ R`, `external = External ∈ R`.

#### Finite-Height Convergence Proof

For any single Babble callable:
- The set of `NodeId`s is **finite and fixed** by the syntax of the callable: $|P|$ parameters + `This` + `External` + $|A|$ syntactic `AllocSite`s + bounded-depth ($k \le 3$) `FieldProj`s over finitely many declared field names $|F|$. Let $N$ be this finite node count.
- Each `HeapNode` can only move monotonically in: `ownership` (height 2: `UNIQUE → LOCAL_FRESH → SHARED`), `summary` (height 1: `false → true`), `fields`/`wildcardFields`/`elements` (subsets of the finite set of $N$ nodes, height $\le N$ per edge), `indexedElements` (bounded by constant literal indices in the body, cleared on `summary`), and `CaptureInfo` (finite `(mut, shallow)`-bucketed slots per `BIP052-D12`).
- Every join/widen is monotone on a finite-height product lattice, so every loop fixed-point iteration in `CoreEffectAnalyzer` is **guaranteed to terminate** in finitely many steps (and in practice 2–3 iterations).

### 5.4 Integration with `BIP052` & Tier 3 Laws

- `BIP052`'s `CallContract`, `CallTransfer.apply(...)`, and `CallbackTransfer` remain the exact call-site engine — they simply take `(AliasHeap, ValueRef)` instead of `Reachability.Origin`, making Step 4 (exclusivity), Step 5 (escapes/demotions), and Step 6 (`ReturnRecipe`) direct queries on `AliasHeap`.
- Add a package-private Tier 3 white-box property suite **`AliasHeapPropertyTestCase`** testing:
  1. Join commutativity, associativity, idempotence, and monotonicity.
  2. Sound strong update (`p.a = b; p.a = Box(4)` drops `b` from `reachable(p)` on `!summary && UNIQUE`).
  3. Automatic weak-update fallback when `summary = true` or `ownership = SHARED` or `|base.nodes| > 1`.
  4. `indexedElements` eviction on demotion/summarization.
  5. Finite-height loop widening convergence on synthetic cyclic heaps.

---

## 6. Pillar 4 (`BIP053-P4`): Canonical Structured `TypedTree` Unifying All 5 Analyzers and `HirBuilder`

### 6.1 Why `TypedTree` (and Why Distinct From `HIR`)

Today, **six** separate analysis/lowering surfaces (spanning 14 classes) independently traverse raw ANTLR4 `ParserRuleContext` trees alongside `TypingResults` side-maps:

1. `FieldInitAnalysis` (1,473 LOC)
2. `EffectCallGraph` (277 LOC)
3. `EffectBodyWalker` (1,620 LOC) + its 5 ANTLR-walking helpers (`InitEffectAnalyzer` 964 LOC, `MatchEffectAnalyzer` 677 LOC, `OperatorAndLoopEffectAnalyzer` 878 LOC, `TryEffectAnalyzer` 339 LOC, `CollectionEffectAnalyzer` 1,007 LOC)
4. `EffectAstExtractors` (1,094 LOC — algebraic term extraction)
5. `ScpAstExtractor` (1,009 LOC — SCP termination extraction, split out of `EffectAstExtractors` in PR #277)
6. `HirBuilder` + `HirDeclLowerer` + `HirCallLowerer` + `HirMatchLowerer` (3,247 LOC)

Every consumer must separately remember how `+=` desugars, where implicit numeric widening occurs, whether `a + b` is a primitive op or an operator method `a.plus(b)`, whether `x(y)` is a direct function call, a constructor, a `ClassValue`, an `Overloaded` call, or an `InvokeValue` on a closure, how default arguments and `...spread` expand, and how `for x in xs` lowers to `range`/`array`/`Iterable`/`Iterator`.

**Why unify `TypedTree` with `TypingResults` (retiring `TypingResults` and `TypedProgram`)?**
Today `TypingResults.java` (16 `IdentityHashMap<ParserRuleContext, ...>` side-tables), `MatchTyper`'s 5 side-maps, `CallSolver`'s 4 side-maps, and `TypedProgram.java` (280 LOC of ANTLR-keyed proxy getters) exist **only** because `TypeChecker` returns a bare `Type` and must stash all resolved call targets, widenings, destructuring plans, SAM wrappers, and `for` protocols in external side-maps keyed by ANTLR nodes. Having `TypeChecker` (`ExpressionTyper`, `CallableTyper`, `ExceptionTyper`, `MatchTyper`, `CallSolver`) return **`TypedExpr` directly** from `synth(...)` / `check(...)` unifies the two:
- Every `TypedExpr` already carries `.type()` and `.capability()`, so intra-pass typing reads `expr.type()` directly while building the canonical tree in one pass.
- **No separate `TypedTreeLowerer` pass is needed**, and **zero** Struct-of-Arrays side-tables remain (`TypingResults.java`, `TypedProgram.java`, and `MatchTyper`/`CallSolver`'s output maps are deleted completely).
- On pre-convergence `SlotInference` rounds, discarding the provisional `TypedProgramTree` on `TypingPass` is identical to (and cheaper than) discarding provisional `TypingResults` maps today.
- `Interpreter` never reads `TypingResults` or `TypedProgram` directly (only its thin `ScopeAnalysis` projection), so unifying `TypingResults` into `TypedTree` has zero impact on `Interpreter`.

**Why not reuse `HIR` for those five analyzers?** Because `HIR` is an *optimization & codegen IR* built **after** effect checking completes (it depends on inferred `EffectSet`s, `IrEffect`, `Purity`, `LoweringTargets`, closure cell promotion, and `ClassShape` layout). `TypedTree` sits one step earlier — emitted directly by `TypeChecker`:

|         Dimension         |                                                                 **`TypedTree`** (`org.babblelang.analysis.typed`)                                                                  |                                             **`HIR`** (`org.babblelang.ir.hir`)                                             |
|---------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------|
| **When built**            | Directly during `TypeChecker` (`TypingPass` output, replacing `TypingResults` + `TypedProgram`) — **before** effect, init, algebraic, and termination analysis                     | **After** effect/ownership/termination analysis succeeds (needs `EffectSet`, `IrEffect`, `LoweringTargets`)                 |
| **Control flow**          | **Structured** (`If`, `While`, `For`, `Match`, `Try`, `Break(loopId, val)`, `Continue(loopId)`, `Return(val)`)                                                                     | **Structured** (also `If`, `While`, `Match`, `Try`, plus lowered `For` loops, `CellNew`/`CellGet`, `RecordReuse`, `Narrow`) |
| **Typing & capabilities** | Exact Babble `Type` + 2×3 `Capability` + resolved target (`BindingId`, `CallableId`, `JavaMember`, `FieldId`) on **every node**                                                    | Lowered JVM/Wasm `IrType` + `PrimitiveKind` + `DispatchTarget` + `IrEffect`                                                 |
| **Desugaring**            | Complete surface desugaring done **once** inside `TypeChecker` (`+=`, `Widen`, `ProtocolCall`, `MethodCall` vs. `InvokeValue`, operator methods, default args, spreads, SAM wraps) | Backend lowering (closure environments, boxing, vtables/itables, `match` decision trees, `try`/`finally` normalization)     |
| **ANTLR4 imports**        | **Zero** (`TypeChecker` is the single ANTLR → `TypedTree` producer; no secondary lowerer!)                                                                                         | **Zero** (`HirBuilder` consumes `TypedTree` directly — retiring `HIR_BRIDGE_CLASSES`'s ANTLR exemption!)                    |

### 6.2 `BIP053-D10`: `TypedTree` Package & Node Inventory

Package: **`org.babblelang.analysis.typed`** (100% ANTLR-free, enforced by `ArchitectureBoundaryTestCase`).

#### Top-Level Program & Declaration Records

```java
record SourceSpan(int line, int column, int endLine, int endColumn) {}
record LoopId(int id) {}
record BindingId(int id, String name, BindingKind kind) {} // LOCAL_DEF, LOCAL_VAR, PARAM, GLOBAL_DEF, GLOBAL_VAR, FIELD

record TypedProgramTree(
        List<TypedTypeDecl> types,
        List<TypedCallable> topLevelCallables,
        List<TypedExpr> topLevelStatements,
        Map<Object, TypedCallable> callablesBySymbol
) {}

record TypedTypeDecl(
        TypeNode typeNode,              // class, record, object, or interface
        List<TypedFieldDecl> fields,
        List<TypedCallable> inits,      // BIP040 constructors
        List<TypedCallable> methods,
        List<TypedCallable> staticMethods
) {}

record TypedCallable(
        Object symbolKey,               // stable Decl/Lambda/Init identity
        String displayName,
        Type.Function signature,        // includes 2x3 capabilities & declared EffectSet
        List<BindingId> params,
        boolean hasThis,
        TypedExpr body,
        SourceSpan span
) {}
```

#### Sealed `TypedExpr` & `TypedPattern` Hierarchy

Every `TypedExpr` carries `int nodeId()`, `Type type()`, `Capability capability()`, and `SourceSpan span()`:

|       Category        |                                                                                                       Sealed `TypedExpr` Variants                                                                                                        |                                                                                                                                                    Single-Point Desugaring Done Directly by `TypeChecker`                                                                                                                                                    |
|-----------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Atoms & bindings**  | `Literal`, `VarRef(BindingId)`, `ThisRef`, `LocalDecl(BindingId, isVar, init)`, `Assign(BindingId, rhs)`                                                                                                                                 | Compound assignments (`x += e`, `x //= e`) desugared once into explicit read + op/method + write (with single-evaluation temp binding for `recv.f += e` / `arr.set(i, ...)`).                                                                                                                                                                                |
| **Control flow**      | `Block(stmts, result)`, `If(cond, thenE, elseE)`, `While(loopId, cond, body)`, `For(loopId, binding, iterable, protocol, body)`, `Break(loopId, value)`, `Continue(loopId)`, `Return(value)`, `Forever(body)`                            | Explicit `LoopId` attached to every `Break`/`Continue` so analyzers never maintain ad-hoc loop stacks; `For` records the exact resolved iteration `ForProtocol` (`RANGE`, `ARRAY`, `ITERABLE`, `ITERATOR`).                                                                                                                                                  |
| **Exceptions**        | `Try(body, catches, finallyBlock)`, `Throw(expr)`                                                                                                                                                                                        | Catch target types pre-resolved (`Type`), no `catchTargetTypes` map lookup.                                                                                                                                                                                                                                                                                  |
| **Pattern matching**  | `Match(scrutinee, arms, elseBranch)` with sealed `TypedPattern` (`Wildcard`, `Bind`, `Literal`, `TypeTest`, `Range`, `InCollection`, `RecordDestructure`, `SeqDestructure`, `Or`)                                                        | All `BIP038` pattern bindings carry explicit `BindingId`s, resolved record field offsets, and narrowed `const @BORROWED` capability where erased.                                                                                                                                                                                                            |
| **Calls & operators** | `CallBabble(target, args, typeArgs)`, `CallJava(methodOrCtor, recv, args)`, `CallCollection(kind, recv, args)`, `InvokeValue(callee, args)`, `NewBabble(typeNode, initTarget, args)`, `RecordNew(typeNode, args)`, `UnaryOp`, `BinaryOp` | **Zero dispatch ambiguity downstream:** operator methods (`a + b` → `a.plus(b)`), default arguments (filled with default thunk/expr), named-argument reordering, `...spread` expansion, overload resolution, and SAM lambda wrapping (`SamWrap(expr, targetInterface)`) are all resolved **once** during typing and stored directly on the `TypedExpr` node. |
| **Members & objects** | `FieldRead(recv, fieldId)`, `FieldWrite(recv, fieldId, rhs)`, `JavaFieldRead`, `JavaFieldWrite`, `ArrayNew`, `CollectionNew`, `Lambda(TypedCallable, captures)`, `BoundMethod(recv, target)`                                             | `BoundMethod` explicitly distinguished from `FieldRead`; lambda capture lists pre-computed.                                                                                                                                                                                                                                                                  |
| **Types & ownership** | `Widen(expr, targetType)`, `Narrow(expr, targetType, capability)`, `TypeTest(expr, targetType)`, `TypeCast(expr, targetType)`, `Move(expr)`, `Freeze(expr)`, `Discard(expr)`, `SamWrap(expr, iface)`                                     | Implicit numeric widening (`int → double`), `is`/`as`, and `move`/`freeze`/`discard` are explicit nodes — retiring `TypingResults.widened` and every other side-map.                                                                                                                                                                                         |

### 6.3 Shared Structured Dataflow Helper & Convergence Integration

1. **One shared structured dataflow join helper (`StructuredFlow<S>`):**
   - Both `FieldInitAnalysis` and `CoreEffectAnalyzer` perform forward abstract interpretation over structured `TypedExpr` (`If`, `While`, `For`, `Match`, `Try`/`Catch`/`Finally`, `Break(loopId)`, `Continue(loopId)`, `Return`, `Throw`).
   - Instead of duplicating `try`/`finally` exceptional-edge joins and `break`/`continue` loop fixed-point plumbing twice (including PR #277's `EffectFlowState.loopBreakEnvs`/`loopContinueEnvs`), `org.babblelang.analysis.typed` provides a ~180-LOC generic `StructuredFlow<S>` helper handling branch joins, dead-after-jump propagation, `LoopId`-keyed break/continue accumulators, and `try`/`catch`/`finally` abnormal-exit merging.
2. **Integration with `TypeChecker.convergeWithEffects`:**
   - `TypeChecker` may run multiple inference/effect convergence rounds when an unannotated lambda or helper's inferred effect refines a slot type.
   - Because each `TypingPass` emits `TypedProgramTree` directly as its output (replacing `TypingPass.output: TypingResults`), `TypeChecker.convergeWithEffects` requires **zero separate re-lowering step**: when effect feedback triggers another typing round, the fresh `TypingPass` naturally produces the updated `TypedProgramTree`, and provisional trees from earlier unconverged rounds are discarded just like provisional `TypingResults` maps today.
3. **Migrating all 5 analyzers (plus helpers) AND `HirBuilder`:**
   - `FieldInitAnalysis` → walks `TypedTypeDecl.inits` via `StructuredFlow`.
   - `EffectCallGraph` → walks `TypedCallable.body` (`CallBabble`, `NewBabble`, `Lambda`, `BoundMethod`).
   - `CoreEffectAnalyzer` (replacing `EffectBodyWalker` and migrating its helpers `InitEffectAnalyzer`, `MatchEffectAnalyzer`, `OperatorAndLoopEffectAnalyzer`, `TryEffectAnalyzer`, and `CollectionEffectAnalyzer` onto `TypedTree`) → walks `TypedCallable.body` with `StructuredFlow`, `AliasHeap` (`BIP053-P3`), and `CallTransfer` (`BIP052`).
   - `AlgebraicTermExtractor` & `ScpTerminationExtractor` (replacing `EffectAstExtractors.java` and `ScpAstExtractor.java`, already split in PR #277) → walk `TypedCallable.body`.
   - `HirBuilder`, `HirDeclLowerer`, `HirCallLowerer`, `HirMatchLowerer` → consume `TypedProgramTree` directly instead of ANTLR `ParserRuleContext` + `ScopeAnalysis`!
4. **Architectural Lock-In & `BIP015` Synergy:**
   - Add `FieldInitAnalysis`, `EffectCallGraph`, `CoreEffectAnalyzer` (and its migrated effect helpers), `AlgebraicTermExtractor`, `ScpTerminationExtractor`, and the entire `org.babblelang.analysis.typed.*` package to `ArchitectureBoundaryTestCase.ANTLR_FREE_ANALYSIS_CORES`.
   - **Empty `HIR_BRIDGE_CLASSES`'s ANTLR exemption** (except `BabbleCompiler`'s top-level driver): `org.babblelang.ir.hir.*` becomes **100% ANTLR-free**!
   - When [`BIP015`](bip015_down-with-the-ants.md) later swaps or wraps ANTLR4, zero analyzers and zero HIR builders change — only the front-end typing/scope passes (`BlockScopes`, `TypeChecks`, `Resolver`, `TypeChecker`) see the parser AST.

---

## 7. Sequenced Implementation Plan (`BIP053-I1`, `BIP053-P2`–`BIP053-P4`)

The four phases are strictly ordered so each phase lands cleanly on its own PR, stays green across all CI legs, and reduces complexity for the next phase:

```mermaid
flowchart LR
    P1["BIP053-I1\nDeclarative JDK Axioms,\nBytecode throwsJavaError\n& AxiomAnalyzer Split"] --> P2["BIP053-P2\nUnified 2x3 Capabilities\n(Retire frozen, Bridge 3,\nreadOnlyNarrowedKeys)"]
    P2 --> P3["BIP053-P3\nAliasHeap Points-To Graph\n& Sound Strong Updates"]
    P3 --> P4["BIP053-P4\nCanonical TypedTree\n(5 Analyzers + HirBuilder\nANTLR-Free)"]
```

### `BIP053-I1` — Declarative JDK Axioms, Bytecode `throwsJavaError`, and `AxiomAnalyzer` Split

- **Primary files:**
  - `[NEW]` `src/main/java/org/babblelang/analysis/AxiomAnalyzer.java`
  - `[MODIFY]` `src/main/java/org/babblelang/analysis/AxiomData.java` (strip ANTLR, add `unordered` & `aliasesElements`)
  - `[MODIFY]` `src/main/java/org/babblelang/axioms/java/util/curated.ba` (and sibling `curated.ba` files: mark unordered hash containers + collection factory `aliasesElements`)
  - `[MODIFY]` `src/main/java/org/babblelang/analysis/BytecodeEffectAnalyzer.java` (infer `throwsJavaError` + SCC propagation)
  - `[MODIFY]` `src/main/java/org/babblelang/analysis/JavaEffectResolver.java` (delete `unorderedHashKeyType`, `isCollectionFactoryMethod`)
  - `[MODIFY]` `src/main/java/org/babblelang/analysis/JavaCallLowering.java` (delete hardcoded `Collections.nCopies` & `throwsJavaError` class whitelist)
  - `[MODIFY]` `src/test/java/org/babblelang/tests/ArchitectureBoundaryTestCase.java` (add `AxiomData` to `ANTLR_FREE_ANALYSIS_CORES`), `AxiomsTestCase.java`
- **Entry criteria:** Clean `origin/master` (post-PR #277).
- **Exit criteria:** Zero hardcoded JDK class/method whitelists in `JavaEffectResolver` or `JavaCallLowering`; `AxiomData` 100% ANTLR-free and `<= 1,200` LOC; `AxiomsTestCase` + `-format -check` + `-crib` coverage (`>= 90%` on modified code) + preemptive `BIP032` trials + full `./src/tools/ci_gate.sh` green.

### `BIP053-P2` — Unified 2×3 Reference Capability System

- **Primary files:**
  - `[MODIFY]` `src/main/antlr4/org/babblelang/parser/Babble.g4` (add pure-`SLL` `const` capability modifier; retire `frozen`), `Formatter.java`
  - `[NEW]` `src/main/java/org/babblelang/analysis/Capability.java` (2×3 `Mutability × Ownership` value type + 36-cell `assignable(source, target)` + viewpoint adaptation)
  - `[MODIFY]` `src/main/java/org/babblelang/analysis/Type.java`, `TypeAlgebra.java`, `TypeVariance.java`, `ModalKindTable.java` (retire `Type.Frozen`; attach `Capability` to parameters, returns, fields, generic type arguments, locals; remove parallel `frozen any` lattice)
  - `[MODIFY]` `src/main/java/org/babblelang/analysis/TypeChecker.java`, `ExpressionTyper.java`, `CallableTyper.java`, `MatchTyper.java`, `Narrowing.java` (position defaults, `const @BORROWED` erased narrowing, `freeze` → `const unique T`)
  - `[MODIFY]` `src/main/java/org/babblelang/analysis/EffectBodyWalker.java`, `EffectFlowState.java`, `EffectEscapeRules.java`, `JavaCallLowering.java` (delete `Bridge 3` gates, `containsFrozen`, and `readOnlyNarrowedKeys`)
  - `[MODIFY]` `src/main/java/org/babblelang/axioms/builtins.ba`, `src/main/java/org/babblelang/axioms/**/curated.ba`, `examples/raytracer/**/*.ba`, `src/test/batest/**/*.batest.md`, plus `[NEW]` `src/test/batest/capabilities/capability_matrix.batest.md` and `CapabilityMatrixPropertyTestCase.java`
  - `[MODIFY]` `docs/design/bip044_babble-hierarchies.md`, `README.md`, `docs/ARCHITECTURE.md`
- **Entry criteria:** `BIP053-I1` merged.
- **Exit criteria:** `frozen` keyword and `Type.Frozen` completely deleted; `readOnlyNarrowedKeys` and `Bridge 3` deleted; pure-`SLL` `ParserGrammarTestCase` green; all 36 cells verified by both `CapabilityMatrixPropertyTestCase` and `.batest.md` specs (`>= 90%` coverage via `-crib`); preemptive `BIP032` campaign (`0` escapes); Argon `examples/raytracer/raytracer_ppm.ba` renders `scene.ppm` byte-for-byte identically on JVM and Wasm 3.0; full `./src/tools/ci_gate.sh` green.

### `BIP053-P3` — `AliasHeap` Points-To / Region Graph with Strong Updates

- **Primary files:**
  - `[NEW]` `src/main/java/org/babblelang/analysis/AliasHeap.java` (`NodeId`, `Ownership`, `HeapNode`, `ValueRef`, transfer ops, `join`/`widen`, `reachable`, `staticallyAliases`, `provenance`)
  - `[MODIFY]` `src/main/java/org/babblelang/analysis/EffectFlowState.java`, `CallTransfer.java`, `CallbackTransfer.java`, `EffectEscapeRules.java`, `EffectBodyWalker.java`
  - `[DELETE]` `src/main/java/org/babblelang/analysis/Reachability.java` (replaced by `AliasHeap.java` + `CaptureInfo` record)
  - `[NEW]` `src/test/java/org/babblelang/analysis/AliasHeapPropertyTestCase.java`, `src/test/batest/soundness/alias_heap_strong_update.batest.md`
- **Entry criteria:** `BIP053-P2` merged.
- **Exit criteria:** `Reachability.Origin`, `PathKey`, and `Provenance` retired; strong field updates (`p.a = b; p.a = Box(4); swap(p.a, b)`) pass while loop-summarized / `SHARED` updates remain strictly conservative; `AliasHeapPropertyTestCase` passes all lattice/monotonicity/convergence laws; `-crib` coverage `>= 90%` + preemptive `BIP032` trials (`0` escapes); full `./src/tools/ci_gate.sh` green.

### `BIP053-P4` — Canonical Structured `TypedTree` (5 Analyzers + `HirBuilder`)

- **Primary files:**
  - `[NEW]` `src/main/java/org/babblelang/analysis/typed/`: `TypedProgramTree.java`, `TypedTypeDecl.java`, `TypedCallable.java`, `TypedExpr.java`, `TypedPattern.java`, `StructuredFlow.java`
  - `[MODIFY]` `src/main/java/org/babblelang/analysis/TypeChecker.java`, `TypingPass.java`, `ExpressionTyper.java`, `CallableTyper.java`, `ExceptionTyper.java`, `MatchTyper.java`, `CallSolver.java` (emit `TypedExpr` / `TypedProgramTree` directly as the output of each `TypingPass`)
  - `[DELETE]` `src/main/java/org/babblelang/analysis/TypingResults.java`, `src/main/java/org/babblelang/analysis/TypedProgram.java` (superseded by `TypedProgramTree`)
  - `[MODIFY]` `FieldInitAnalysis.java`, `EffectCallGraph.java` (migrate to `TypedTree` + `StructuredFlow`)
  - `[NEW]` `CoreEffectAnalyzer.java` (replacing `EffectBodyWalker.java`), `AlgebraicTermExtractor.java` & `ScpTerminationExtractor.java` (replacing `EffectAstExtractors.java` and `ScpAstExtractor.java`), plus migrating `InitEffectAnalyzer.java`, `MatchEffectAnalyzer.java`, `OperatorAndLoopEffectAnalyzer.java`, `TryEffectAnalyzer.java`, and `CollectionEffectAnalyzer.java` onto `TypedTree`
  - `[MODIFY]` `src/main/java/org/babblelang/ir/hir/HirBuilder.java`, `HirDeclLowerer.java`, `HirCallLowerer.java`, `HirMatchLowerer.java` (consume `TypedProgramTree`; retire ANTLR imports from `org.babblelang.ir.hir.*`)
  - `[MODIFY]` `src/test/java/org/babblelang/tests/ArchitectureBoundaryTestCase.java` (lock all 5 analyzers + migrated effect helpers, `org.babblelang.analysis.typed.*`, and `org.babblelang.ir.hir.*` ANTLR-free)
  - `[MODIFY]` `docs/ARCHITECTURE.md`, `docs/design/bip036_compiler-simplification-and-god-class-splits.md`
- **Entry criteria:** `BIP053-P3` merged.
- **Exit criteria:** `TypingResults.java` and `TypedProgram.java` deleted (unified into `TypedProgramTree`); all five front-end analyzers (plus migrated effect helpers) and all of `org.babblelang.ir.hir.*` are 100% ANTLR-free and enforced by `ArchitectureBoundaryTestCase`; `EffectBodyWalker.java`, `EffectAstExtractors.java`, and `ScpAstExtractor.java` deleted; 100% behavioral, `HIR`/`wat` golden, and Argon `scene.ppm` parity; `-crib` coverage `>= 90%` + preemptive `BIP032` trials (`0` escapes); full `./src/tools/ci_gate.sh` green.

---

## 8. Cross-Phase Verification Protocol

Every phase (`BIP053-I1`, `BIP053-P2`–`BIP053-P4`) follows the repository's mandatory verification bar (`AGENTS.md`):
1. **Unit & boundary gates:** `mvn -q test -PO2 -Dtest=ArchitectureBoundaryTestCase,RuntimeBoundaryTestCase,ParserGrammarTestCase,AxiomsTestCase` plus phase-specific Tier 3 property suites (`CapabilityMatrixPropertyTestCase`, `AliasHeapPropertyTestCase`, `CallTransferPropertyTestCase`, `EffectLatticePropertyTestCase`).
2. **`-crib` coverage hill-climbing (`BIP041`):** Build (`mvn -q package -DskipTests`), start `-crib`, and drive every newly added or modified class to **`>= 90%` line and branch coverage** via `.batest.md` specs + Java unit tests for unreachable lattice combinations.
3. **Preemptive `BIP032` adversarial trials:** Run targeted red-team trials across `interpret`, `-O0`, `-O1`, `-O2`, and `wasm-O1`/`wasm-O2` trying to break the phase's invariants (36-cell capability laundering, erased narrowing, strong-update loop aliasing, `TypedTree` desugaring edge cases); remediate every escape at its root cause before merging and commit each counterexample under `src/test/batest/soundness/`.
4. **Full CI parity & Argon golden:** `./src/tools/ci_gate.sh` (all 11 parallel jobs, 6-scope JaCoCo gate, `-format -check`, Spotless, file-size audit) and byte-identical `examples/raytracer/assets/scene.ppm` on JVM and WebAssembly 3.0.
