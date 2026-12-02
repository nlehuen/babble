# BIP053: Sound Babble Core — 2×3 Reference Capabilities, `AliasHeap`, and Canonical `TypedTree`

|                   |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                |
|-------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**           | 053                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                            |
| **Date**          | 2026-12-01                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                     |
| **Status**        | Draft (`BIP053-D6`–`BIP053-D9` settled, `BIP053-Q1` → `BIP053-D9`; `BIP053-D1`–`BIP053-D5` revised on 2026-12-02 after review and awaiting review of §4: transfer vs. view relations, viewpoint adaptation, `AliasHeap`-gated `freeze`, borrow liveness, capability-preserving narrowing, immutable `unique T`; `BIP053-P1`–`BIP053-P3` planned, landing in order; Java interop, including this BIP's former first pillar and its two decisions, moved to [`BIP054`](bip054_java-interop-on-a-sound-core.md) as `BIP054-P1` and `BIP054-D1`–`D2`)                                                                                                                                                                                                                                                                                                                              |
| **Depends on**    | Function effects & ownership (`RM002`/`RM007`, [bip007_effects.md](bip007_effects.md)), static typing ([bip008_static-typing.md](bip008_static-typing.md)), pure-by-default effects (`RM008`, [bip016_consolidating-effect-annotations.md](bip016_consolidating-effect-annotations.md)), compiler simplification ([bip036_compiler-simplification-and-god-class-splits.md](bip036_compiler-simplification-and-god-class-splits.md)), Babble hierarchies ([bip044_babble-hierarchies.md](bip044_babble-hierarchies.md)), and unified `CallContract` & formal effect-checker architecture (`RM032`, [bip052_unified-call-contract-and-effect-checker.md](bip052_unified-call-contract-and-effect-checker.md))                                                                                                                                                                    |
| **Scope**         | Babble's own type and effect system, made sound **in isolation**, with Java reaching it only through `CallContract`s from an external provider (§3; Java interop is [`BIP054`](bip054_java-interop-on-a-sound-core.md)). Three structural upgrades eliminate the recurring soundness debt exposed by `BIP032` Rounds 1–22: **(1)** a unified 2×3 reference capability grid `{const, mut} × {unique, @BORROWED, shared}` with transfer and view relations, viewpoint adaptation, and an `AliasHeap`-gated `freeze`, retiring `frozen`, `Bridge 3`, and `readOnlyNarrowedKeys`; **(2)** a finite-height `AliasHeap` points-to/region graph with sound strong field updates replacing flat `Reachability.Origin` + `PathKey`; and **(3)** a canonical, ANTLR-free structured `TypedTree` (`org.babblelang.analysis.typed`) unifying all five front-end analyzers and `HirBuilder` |
| **Compatibility** | Breaking by design. Every Babble program lives in this monorepo (`examples/`, `src/test/batest/`, `src/main/java/org/babblelang/axioms/`), so each phase changes the language outright and migrates every user in the same change: no deprecation period, no dual syntax, no compatibility flag (§1.2).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                        |

---

## 1. Executive Summary

### 1.1 Empirical Motivation: What `BIP032` Round 22 Revealed After `BIP052`

[`BIP052`](bip052_unified-call-contract-and-effect-checker.md) (`RM032`) eliminated an entire class of call-transfer, callback-forwarding, and closure-capture bugs by unifying Babble calls, Java calls, core collections, and SAM callbacks behind one ANTLR-free `CallContract` semilattice and a single 8-step `CallTransfer.apply(...)`.

Yet the very next adversarial campaign — **`BIP032` Round 22** (merged in PR #277 at `53e9698c`: 55 confirmed jailbreaks across all six surfaces, remediated and promoted into 8 `src/test/batest/soundness/` suites with `0` open jailbreaks) — exposed **four deeper structural fault lines** that sit *outside* `CallTransfer`. One is about Java: hardcoded JDK knowledge leaking back into `JavaEffectResolver` and `JavaCallLowering`, which [`BIP054`](bip054_java-interop-on-a-sound-core.md) addresses together with the rest of Java interop. The other three are about Babble's own type and effect system:

1. **A split immutability model (`frozen T` in Hierarchy 1 vs. `@CONST`/`@BORROWED`/`shared`/`unique` in Hierarchy 2):** Because `frozen T` lived as a separate data-type wrapper (`Type.Frozen`) while mutable references defaulted to `mut`-capable values in fields, collections, returns, and narrowed `any` branches, closing PR #277's type/ownership escapes required fragile cross-hierarchy patches: `Bridge 3` return-through-borrow smuggling gates (`frozen T` → `@CONST @BORROWED` → unfrozen return), `EffectEscapeRules.containsFrozen`, `JavaMethod`/`Optional.orElse` `frozen`-preservation fixes, `TypeVariance` mutable-callback covariance rejection on borrowed generic interfaces, `MatchTyper` invariant generic record union destructuring, and a flow-sensitive `readOnlyNarrowedKeys` side-table in `EffectFlowState` (added in PR #277) to stop raw `is` / `if x is array of string?` from laundering erased types into writable aliases.
2. **A flat, 12-field `Reachability.Origin` + `PathKey` alias abstraction:** `Reachability.java` (1,253 LOC) approximates heap graphs with a flat product of 12 fields (`Provenance self`, `Provenance elements`, `boolean shallow`, `directKeys`, `elementKeys`, `CaptureInfo`, depth-$k$ `PathKey` strings, and `fieldPaths` / `indexedElements`). Closing PR #277's ownership escapes required adding `Origin.withElementPaths`, `fieldPaths` `ANY_FIELD` propagation for multi-hop field stores, a stricter `deriveIndexed` guard, and `EffectFlowState.loopBreakEnvs`/`loopContinueEnvs` for moved `unique` variables across `continue` back-edges — yet flat provenance still cannot represent arbitrary multi-hop aliasing (`a.b.c`) or **strong updates** (`p.a = b; p.a = Box(4); swap(p.a, b)`).
3. **Multiple parallel walkers over raw ANTLR4 parse trees:** Even after PR #277 split `ScpAstExtractor.java` (1,009 LOC) out of `EffectAstExtractors.java` (1,094 LOC, now algebraic extraction only — finishing `BIP036-P6`'s file split), **five** distinct front-end analyzers (`FieldInitAnalysis` 1,473 LOC; `EffectCallGraph` 277 LOC; `EffectBodyWalker` 1,620 LOC plus its 5 ANTLR-walking helpers `InitEffectAnalyzer` 964 LOC, `MatchEffectAnalyzer` 677 LOC, `OperatorAndLoopEffectAnalyzer` 878 LOC, `TryEffectAnalyzer` 339 LOC, `CollectionEffectAnalyzer` 1,007 LOC; `EffectAstExtractors` 1,094 LOC; and `ScpAstExtractor` 1,009 LOC) **plus** `HirBuilder` and its three lowerers (`HirBuilder` 1,211 + `HirDeclLowerer` 1,024 + `HirCallLowerer` 748 + `HirMatchLowerer` 264 = 3,247 LOC) all independently re-decode ANTLR4 `ParserRuleContext` trees, `TypingResults` side-maps, compound assignment `+=`, numeric widening, operator-method desugaring, default arguments, `for` iterable protocols, and spread arguments. Whenever one walker desugars a construct slightly differently from another, a `BIP032` parity or soundness escape appears.

### 1.2 Goals & Non-Goals

**Goals:**
- Make the core sound **in isolation**: state the soundness argument (§4.8) relative to one requirement on external callees — their `CallContract`s over-approximate what they do — so that it holds without trusting anything about Java (§3).
- Replace `frozen T`, `Bridge 3`, and `readOnlyNarrowedKeys` with one **2×3 reference capability grid** `{const, mut} × {unique, @BORROWED, shared}` carrying two relations — **transfer** at binding points and **view** under type constructors — plus a viewpoint-adaptation table and an `AliasHeap`-checked `freeze`, where `const` is unmarked in every position (there is no `const` keyword; `mut` is the only mutability word), and `mut shared ⇒ const shared` is ❌, so `const shared` means deeply immutable (`BIP053-P3`, after `BIP053-P2`).
- Replace flat `Reachability.Origin` + `PathKey` + `Provenance` with a finite-height **`AliasHeap`** points-to/region graph supporting sound strong field updates on non-summary singleton owned nodes (`BIP053-P2`).
- Introduce one canonical, ANTLR-free, structured **`TypedTree`** (`org.babblelang.analysis.typed`) emitted **directly** by `TypeChecker` as the output of each `TypingPass` — **unifying and retiring `TypingResults` and `TypedProgram`** — and migrate all five front-end analyzers **and** `HirBuilder` onto it, locking them ANTLR-free in `ArchitectureBoundaryTestCase` (`BIP053-P1`).

**Compatibility policy:** Babble has no users outside this repository: every `.ba` program, `.batest.md` spec, axiom file, and example lives in this monorepo. `BIP053` therefore treats breaking language changes as acceptable whenever they make the language simpler or sounder. Each phase changes syntax and semantics outright and migrates every affected file in the same change, verified by the full CI gate and the Argon `scene.ppm` golden. Design choices in this BIP are never made to keep old programs compiling; where an earlier draft kept one for that reason (`unique T` meaning *mutable* unique), it has been removed.

**Non-Goals:**
- Java interop: what to verify or trust about Java callees, the top contract for unknown ones, and the declarative JDK axioms are [`BIP054`](bip054_java-interop-on-a-sound-core.md).
- Replacing ANTLR4 itself (remains [`BIP015`](bip015_down-with-the-ants.md); `BIP053-P1` shrinks `BIP015`'s parser-replacement blast radius to just `BlockScopes`, `TypeChecks`, `Resolver`, `TypeChecker`, `Formatter`, and `Interpreter`).
- Implementing multi-threaded parallelism (`BIP043`) or native Perceus RC (`BIP050`) — though `BIP053-P3` directly simplifies both (`const shared` subsumes `frozen` for `Sync`, and `const unique` preserves refcount-1 ownership for FBIP/Perceus reuse).
- Adding lifetime parameters (`'a`) to Babble's surface syntax — `@BORROWED` remains zero-annotation; returned borrows are checked by intra-procedural borrow liveness on `AliasHeap` (§4.6). Why Babble has no Rust-style borrow checker is §1.6.
- Backward compatibility: deprecation periods, dual old/new syntax, compatibility flags, or migration tooling for code outside the repository.
- Owned (`unique`) fields and destructive field reads: stored positions stay non-`unique`, as today (`BIP044` §6.2). A later BIP can add them on top of the grid. The hard part is an owned field inside an aliased object: while one path borrows `h.f`, another path to `h` (a global, another parameter, a callee) could take `h.f` out and mutate it as its sole owner under the borrow. Preventing that takes either Pony-style rules (values leave an owned field only by an atomic swap, and an owned field read through a `shared` or `@BORROWED` base yields no usable reference) or a borrow checker that works across calls. Neither fits `BIP053`'s annotation-free, frame-local `@BORROWED`. The tractable variant for that future BIP is **object-private** owned fields (`BIP002-D10`: reachable only as `this.f`). They confine every loan, swap, and write to the class's own methods, and the remaining re-entrancy hazard becomes a check the effect system can make: while a loan of `this.f` is live, no call may write an object that may alias `this` (a deep, sound version of `BIP007-D9`'s call-site exclusivity with `this` as a participant — today's check is shallow, §5.3).

### 1.3 Target Front-End Architecture

```mermaid
flowchart TB
    SRC["Babble Source (.ba)"] --> PARSE["ANTLR4 Parse Tree\n(Parser + Formatter + Interpreter)"]

    PARSE --> FE["BlockScopes -> TypeChecks -> Resolver -> TypeChecker\n(2x3 Reference Capabilities — BIP053-P3;\ndirect TypedTree emission retiring TypingResults — BIP053-P1)"]
    FE -->|"direct TypingPass output\n(replaces TypingResults + TypedProgram)"| TT["Canonical Structured TypedTree\n(org.babblelang.analysis.typed — ANTLR-free)"]

    TT --> FIA["FieldInitAnalysis\n(ANTLR-free)"]
    TT --> ECG["EffectCallGraph\n(ANTLR-free)"]
    TT --> CEA["CoreEffectAnalyzer\n(AliasHeap + CallTransfer — BIP053-P2)"]
    TT --> ALG["AlgebraicTermExtractor + ScpTerminationExtractor\n(ANTLR-free)"]
    TT --> HB["HirBuilder / HirDeclLowerer / HirCallLowerer / HirMatchLowerer\n(ANTLR-free — BIP053-P1)"]

    EXT["External contract provider\n(Java interop — BIP054)"] -->|"CallContracts"| CEA
    CEA -->|"effect feedback\n(shape-gated)"| FE
    HB --> HIR["Unified Typed HIR -> -O0 / -O1 / -O2 -> JVM & Wasm 3.0"]
```

### 1.4 Decisions (`BIP053-D1`–`BIP053-D9`)

`BIP053-D6`–`BIP053-D9` are settled. `BIP053-D1`–`BIP053-D5` were revised on 2026-12-02 after a review of the capability matrix and await review of §4 before the BIP returns to *Decided*.

|       ID        |    Phase    |                                                                                                                                                                                                                                                                                                                              Decision Summary                                                                                                                                                                                                                                                                                                                               |
|-----------------|-------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **`BIP053-D1`** | `BIP053-P3` | Adopt a 2×3 capability grid `{const, mut} × {unique, @BORROWED, shared}` with **two relations**: **transfer** (`⇒`, at binding points; one implicit rule — ownership may only weaken along `unique ≤ shared ≤ @BORROWED`, and `mut` may only drop into `const @BORROWED` — plus `freeze`, each allowed cell classified as move, demote, loan, copy, or freeze) and **view** (`≤:`, under type constructors: identity plus loans only). Joins follow the transfer order (top `const @BORROWED`); field and element reads follow one viewpoint-adaptation table; deeply immutable types collapse all 6 cells via `ModalKindTable` mode crossing.                              |
| **`BIP053-D2`** | `BIP053-P3` | Forbid **`mut shared ⇒ const shared` (`❌`)**, and never produce `mut` from `const` through transfer, view, reads, narrowing, or `as`. With `BIP053-D3`'s gate, no live `mut` reference reaches a `const unique` or `const shared` graph, so `const shared` guarantees deep immutability and **retires `frozen` completely**.                                                                                                                                                                                                                                                                                                                                                |
| **`BIP053-D3`** | `BIP053-P3` | `const unique` is produced only by `freeze` (`def freeze of T = fn (t: mut unique T): unique T -> (move(t))`: explicit `freeze(move(x))` on a named binding, implicit on a temporary), which requires `AliasHeap` to prove every node of the graph `UNIQUE`; transferring into any `unique` slot requires the same proof. Freezing is one-way; `const unique` demotes to `const shared` when aliased or stored, and enables `FbipReusePass` collection reuse and future `BIP050` Perceus reuse while held.                                                                                                                                                                  |
| **`BIP053-D4`** | `BIP053-P3` | Uniform defaults with **no `readonly`, `borrow`, or `const` keyword**: parameters, returns, and annotated locals read capability words the same way (bare `T` = `const @BORROWED`, `mut T` = `mut @BORROWED`, `shared T` = `const shared`, `mut shared T` = `mut shared`, `unique T` = `const unique`, `mut unique T` = `mut unique`). Stored heap positions (fields, `list of T`, `array of T`, globals) default to **`const shared`**, take `mut T` for `mut shared`, and are never `@BORROWED` or `unique`. Type variables are capability-free. An unwritten mutability means `const` in every position, including under `unique`, so `mut` is the only mutability word. |
| **`BIP053-D5`** | `BIP053-P3` | Narrowing (`is`, `match`) and `as` **keep the source capability** when the runtime test verifies the whole data type, and yield **`const @BORROWED`** when it cannot verify type arguments (erased generics, JVM-covariant arrays); neither ever adds `mut` or changes ownership. Retires `readOnlyNarrowedKeys` and `Bridge 3` entirely.                                                                                                                                                                                                                                                                                                                                   |
| **`BIP053-D6`** | `BIP053-P2` | Replace flat `Reachability.Origin` + `PathKey` + `Provenance` with a finite-height **`AliasHeap`** (`NodeId → HeapNode`) + `ValueRef(Set<NodeId>, boolean moved)` inside `EffectFlowState.FlowEnv`, with `UNIQUE`-gated `indexedElements`, per-parameter `Region`s instead of edges to `External`, root-based `exposes`/`owners` provenance, and shallow `BIP007-D9` exclusivity; only `UNIQUE` facts are load-bearing.                                                                                                                                                                                                                                                     |
| **`BIP053-D7`** | `BIP053-P2` | Allow **sound strong field updates** (`fields[f] = rhs.nodes`) only on a singleton, non-summary, `UNIQUE`/`LOCAL_FRESH` node not captured by a live closure, with recency-abstracted loop allocations, exceptional edges joined at every may-throw point, and `mut` call arguments havocked (with `External` for non-hermetic callees); weak union (`∪=`) everywhere else.                                                                                                                                                                                                                                                                                                  |
| **`BIP053-D8`** | `BIP053-P1` | Introduce canonical structured **`TypedTree`** (`org.babblelang.analysis.typed`) emitted **directly** by `TypeChecker` as the output of each `TypingPass` — unifying and retiring `TypingResults` and `TypedProgram` (no separate post-pass lowerer) — with structured `If`/`While`/`For`/`Match`/`Try` + explicit `LoopId` targets and one shared structured dataflow join helper. Migrate all five front-end analyzers (`FieldInitAnalysis`, `EffectCallGraph`, `CoreEffectAnalyzer` + helpers, `AlgebraicTermExtractor`, `ScpTerminationExtractor`) **and** `HirBuilder` onto `TypedTree`, locking all of them ANTLR-free in `ArchitectureBoundaryTestCase`.             |
| **`BIP053-D9`** | `BIP053-P3` | Settles `BIP053-Q1`: Babble has **no storable read-only alias** of a possibly mutable object. `shared T` stays deeply immutable, a function that stores without mutating takes `shared T` (frozen arguments) or `mut shared T` (mutable ones), and programs build mutably, then freeze and share (§1.5).                                                                                                                                                                                                                                                                                                                                                                    |

### 1.5 Questions

- **`BIP053-Q1` — Storable read-only aliases** *(settled as `BIP053-D9`: option (a))*. Today `shared x: T` (`BIP044` §4.1) means "may retain, cannot mutate": a storable read-only alias that coexists with mutable aliases. `BIP053-D2` makes `shared T` mean `const shared`, deeply immutable, so such a parameter now rejects mutable arguments, and `mut shared T` rejects frozen ones. A function that stores its argument without mutating it (an observer list, a registry, `HittableList.add`, a Java method that retains a parameter) must pick one side or be written twice. Options: (a) accept it and write `mut shared`, so frozen values cannot be stored there; (b) add a seventh capability, a storable read-only alias (Pony's `box` held in a field), with reads through it read-only and no deep-immutability promise; (c) mutability polymorphism on parameters, so one signature accepts `const shared` and `mut shared` and keeps the caller's mutability.
  - **Decision (`BIP053-D9`):** (a). Checked against `examples/raytracer/`, the largest Babble program: it never stores a reference to an object that is still being mutated. It builds the scene mutably (a `HittableList`, a `lights` list), hands it off once (`BVHNode.fromList`, `Scene(...)`), and from then on only reads it. The only mutable objects of the render phase are the per-row `Rng`, always borrowed (`mut rng: Rng`) and never stored, and the pixel sink. Of its 9 `shared` parameters, the 3 that store something (`HittableList.add`, `RoundCone.capsule`'s material, and the elements of `BVHNode.build`'s list) store frozen values, and the other 6 only read or return their argument (§4.12). Parallel rendering (`raytracer_jvm.ba`, `threads > 1`) shares the scene across threads, which under `BIP043` requires `Sync`; `const shared` gives that directly, while a stored read-only view of a still-mutable object (b) could not cross threads. Mutability polymorphism (c) would not help either: `HittableList.add` stores into a list whose element capability is part of the list's type. (b) remains possible as a later addition if a program needs a stored read-only reference to an object that keeps changing.

### 1.6 Why No Rust-Style Borrow Checker

Babble has no lifetimes, and its `mut` exclusivity is a shallow bug catcher rather than a no-alias guarantee. This is a standing decision, not one `BIP053` introduces: `BIP007` §1.3 lists "Rust lifetime annotations (`'a`)" as a non-goal and makes "unannotated Babble scripts must continue to work" a goal, and `BIP007-D9` defines plain `mut` exclusivity as "a shallow, purely static bug catcher" with "no deep non-aliasing guarantee". `BIP053` keeps it, for these reasons.

**Memory safety is the runtime's job.** Rust's borrow checker exists mostly to rule out dangling references and use-after-free without a garbage collector. Babble runs on the JVM and on WasmGC, where neither can happen. What remains is *semantic* aliasing, and `BIP053` covers each guarantee it needs with a dedicated mechanism, none of which relies on two `mut` arguments being disjoint:

|                                Guarantee                                 |                                              Mechanism, without lifetimes                                              |
|--------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------|
| A `pure` function mutates nothing visible                                | Every write is attributed to whoever can reach the object (`owners`, §5.3), so passing two aliases cannot hide a write |
| `const shared` is deeply immutable (and therefore `Sync` under `BIP043`) | `freeze` and `unique` transfers are gated on deep uniqueness (§4.5)                                                    |
| In-place reuse, Perceus, moving data across threads                      | `unique`, checked deeply (§4.5, §5.3)                                                                                  |
| A borrowed value is never stored                                         | Borrows cannot transfer to storable positions (§4.3); borrow liveness covers returned borrows (§4.6)                   |

**What Babble gains:**

- No lifetime annotations and no lifetime errors: code needs only `mut`, `shared`, and `unique`, mostly inferred.
- Ordinary object graphs stay ordinary — observers, caches, back-pointers, graphs, doubly linked structures — where Rust needs `Rc<RefCell<…>>`, arenas, or indices.
- It matches Java interop: no exclusivity guarantee survives a call into unverified Java (`BIP054`'s top contract), so a Rust-grade guarantee would end at the boundary anyway.
- A small checker: no cross-function lifetime inference, no lifetime variance; borrow liveness (`BorrowLiveness`) is one backward pass per function (§4.6).

**What Babble gives up:**

- **Aliased mutation stays legal.** `swap(mut p.a, mut p.b)` is accepted even when `p.a` and `p.b` are the same object (`Pair(x, x)`). The result is a logic bug, not unsoundness.
- **Iterator invalidation is only partly caught.** `for x in xs then (xs.add(x))` is rejected in `pure`/`hermetic` functions when `xs` is named directly or through a tracked local alias (`BIP013`); through any other alias, or in an `io` function, it fails at runtime with `ConcurrentModificationException`.
- **Fewer no-alias facts for the optimizer.** Two `mut` parameters may alias, so forwarding a stored value from one to a read of the other is blocked, as in C without `restrict`; only `unique` parameters give no-alias facts.
- **Coarser returned borrows.** Without `'a`, `fn (a: Box, b: Box): Box` is assumed to borrow from both arguments, so callers keep both locked while the result is live.
- **Fine-grained parallel mutation is harder.** Rust can split one `&mut` slice across threads (`split_at_mut`); Babble splits into `unique` pieces or shares only frozen data (`BIP043`).
- **Owned fields are hard** (§1.2): borrowing an owned field of an aliased object needs Pony's swap-only rule or a borrow checker that works across calls.

**Middle ground considered, and deferred.** Plain `mut` exclusivity could be made deep and sound without lifetimes: each non-`unique` parameter gets one region for its contents (§5.3 rule 1), two `mut` arguments may not share a region, and `swap(mut p.a, mut p.b)` is rejected unless `p` is `unique`. That would remove the first and third costs above for `mut` parameters, but it rejects legitimate code that updates two parts of one shared object through helpers, and it turns every `mut` parameter into a soundness promise the checker must keep. Since the costs above concern bug-catching and optimization rather than soundness, the decision is deferred until there is evidence: how often deep exclusivity would reject code in `examples/` and `src/test/batest/`, and what no-alias facts would buy in the optimizer.

---

## 2. State of the Art

`BIP053` synthesizes four well-established compiler designs, adapting each to Babble's ergonomics (no lifetime annotations, pure-by-default effects, JVM + Wasm 3.0 parity):

|                                         Reference System                                         |                                                                                                                                                                Core Mechanism                                                                                                                                                                 |                                                                                                                                                                                                                                                                                                                                                                                                                       How `BIP053` Adapts It                                                                                                                                                                                                                                                                                                                                                                                                                       |
|--------------------------------------------------------------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Pony** (Clebsch et al., *Deny Capabilities for Safe, Fast Actors*, AGERE 2015)                 | 6 reference capabilities (`iso`, `val`, `ref`, `box`, `trn`, `tag`) formed by denying local/global read/write aliases; notably `ref` (mutable shared) **cannot** subtype `val` (immutable shared) because live mutable aliases would break `val`'s deep immutability, whereas both `ref` and `val` subtype `box` (read-only view).            | `BIP053-P3` adopts Pony's key rule — a mutable shared reference (`ref`) never becomes an immutable shared one (`val`) — on a **2×3 grid**: `mut unique` ≈ `iso`, `const unique` ≈ immutable `iso` (one-way frozen sole owner), `const shared` ≈ `val`, `mut shared` ≈ `ref`, `const @BORROWED` ≈ frame-scoped `box`, and `mut @BORROWED` ≈ a frame-scoped mutable loan (with only shallow call-site exclusivity, unlike Rust's `&mut`). Pony keeps `iso` deeply isolated *statically* (only sendable values may be written into an `iso`; reads through it are viewpoint-adapted, `iso ▷ ref = tag`). Babble instead checks deep uniqueness with `AliasHeap` at `freeze` and at `unique` transfers (§4.5), and adapts reads through one table (§4.4). Because borrows are frame-scoped and non-storable, Babble needs no `trn`, no `tag`, and no `recover` blocks. |
| **Rust** (`THIR`, NLL/Polonius, `&T` vs. `&mut T`)                                               | Typed High-Level IR (`THIR`) sits between HIR type-checking and MIR/analysis, desugaring overloaded operators, method receivers, implicit coercions, and patterns once so exhaustiveness, borrow checking, and MIR building share one representation.                                                                                         | `BIP053-P1`'s **`TypedTree`** is Babble's `THIR`: it preserves structured control flow (`If`, `While`, `For`, `Match`, `Try` with explicit `LoopId` targets) rather than flattening to a CFG, because Babble's five analyzers and `HirBuilder` all operate naturally on structured trees. Unlike Rust, Babble's `@BORROWED` has no named lifetime parameters `'a`; frame-local borrows obey call-scoped return-through-borrow checked by `AliasHeap`.                                                                                                                                                                                                                                                                                                                                                                                                              |
| **OxCaml** (Lorenzen et al., *Oxidizing OCaml with Locality / Uniqueness / Modes*, 2024–2025)    | Modes (`local`/`global`, `unique`/`aliased`, `once`/`many`) with **mode crossing**: deeply immutable values freely cross locality and uniqueness boundaries without wrapper types.                                                                                                                                                            | Babble already has `ModalKindTable` (`BIP027-I5`). In `BIP053-P3`, deeply immutable types (9 core scalars, `null`, deep `record`s, stateless `object`s, `range of T`, `immutable` Java classes) cross all 6 cells of the 2×3 matrix automatically, so `int`, `string`, `Vec3`, and `AABB` never require `mut`, `shared`, or `unique` annotations in any position.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  |
| **Shape Analysis & Points-To Graphs** (Sagiv, Reps & Wilhelm; Chase–Wegman–Zadeck summary nodes) | Abstract heap graphs distinguish **singleton concrete allocation sites** (`summary = false`, allowing sound **strong updates** `n.f := rhs`) from **summary nodes** (`summary = true` created across loop iterations or joins, requiring **weak updates** `n.f ∪= rhs`), guaranteeing finite lattice height when allocation sites are finite. | `BIP053-P2`'s **`AliasHeap`** uses finite syntactic allocation/parameter `NodeId`s plus `boolean summary` set on loop back-edge merges. That gives Babble exact field-level points-to precision, sound strong updates on fresh/unique local objects, and guaranteed loop fixed-point termination without unbounded path expansion.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                 |

---

## 3. The Core Boundary: Babble in Isolation

`BIP053` makes Babble's own type and effect system sound **in isolation**, and defines exactly where Java enters it.

**The core** is everything whose semantics Babble owns: Babble source (functions, lambdas, classes, records, objects, interfaces), the prelude declared in `builtins.ba`, the core collections (`list`, `set`, `sortedset`, `map`, `sortedmap`, `entry`), operators on scalars, and `std/` modules written in Babble. The analysis checks all of it.

**External callees** are everything else: Java classes, methods, constructors, and fields; Java implementations of interfaces; SAM adapters to Java interfaces. They reach the core only as a `CallContract` (`BIP052`) from an **external contract provider**. The core places one requirement on the provider:

> Each contract must **over-approximate** what the callee can do: the capabilities it takes and returns, what it retains, mutates, and aliases, its effects (including whether it is hermetic, `BIP053` §5.3 rule 10), what it may throw, and how it uses callbacks.

§4.8's soundness argument holds relative to that requirement. The least informative contract that satisfies it for any callee is the **top contract**, defined in `BIP054` §2: with it for every Java callee, the core is sound without trusting anything about Java.

`BIP053` changes the provider only where the core's vocabulary changes. Today's provider (the `BIP019` tiers: curated axioms, then bytecode analysis, then unconstrained) keeps working, with its words mapped onto capabilities:

|               Today's Java profile                |                                                                                                                                          Capability in `BIP053`                                                                                                                                           |
|---------------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| Unannotated reference parameter (may be retained) | `mut shared`, whether or not it is marked `mut`: the grid has no storable read-only alias of a possibly mutable object (`BIP053-D9`), so a frozen instance of a mutable class cannot be passed (`BIP053-D9`); a deeply immutable value, including an instance of a `def`-only class, crosses modes (§4.9) |
| `borrow` parameter (not retained)                 | `const @BORROWED`, or `mut @BORROWED` if marked `mut`                                                                                                                                                                                                                                                     |
| Return of a mutable class                         | `mut shared`                                                                                                                                                                                                                                                                                              |
| `fresh` return                                    | `mut unique` temporary (`LOCAL_FRESH` when `aliasesElements`)                                                                                                                                                                                                                                             |
| `immutable` class                                 | deeply immutable (§4.9)                                                                                                                                                                                                                                                                                   |

Everything else about Java — what to verify, what to trust, the top contract for unknown callees, and the declarative JDK axioms formerly planned here — is [`BIP054`](bip054_java-interop-on-a-sound-core.md).

---

## 4. Reference Capabilities (`BIP053-P3`): Unified 2×3 Capability System

### 4.1 Why Retire `frozen`?

In Babble today ([`BIP044`](bip044_babble-hierarchies.md) §3–§6), deep immutability (`frozen T`) sits in **Hierarchy 1 (Data Types)** while ownership and mutability (`unique`, `shared`, `@BORROWED`, `@CONST`, `mut`) sit in **Hierarchy 2 (Reference Capabilities)**. That split creates four recurring friction points:

1. **Duplicate immutability vocabulary:** Users must reason about *both* `@CONST` ("I won't mutate this") *and* `frozen T` ("nobody can mutate this"), and annotate record fields with `frozen Sdf` (32 times in `examples/raytracer/` alone) even when immutability is what they want by default.
2. **Return-through-borrow smuggling (`Bridge 3`):** Because bare `Box` in a return position meant "mutable `Box`", lending `frozen Box` to `fn (b: Box): Box` would allow returning an unfrozen mutable `Box` unless blocked by an ad-hoc return-type gate (`Bridge 3`, `EffectEscapeRules.containsFrozen`).
3. **Erased narrowing side-tables (`readOnlyNarrowedKeys`):** Narrowing `x: any` via `if x is array of string?` cannot produce a `frozen` type (it may have live mutable aliases) and cannot produce a mutable type (writing would cause heap pollution via `array of string?` vs. `array of string`), forcing `EffectFlowState.readOnlyNarrowedKeys` as a third, flow-only read-only bit outside the type system.
4. **Mutable-by-default heap storage:** `def items: list of Box` and `def b: Box` silently allowed shared mutation, pushing Babble away from its pure-by-default philosophy (`BIP016`).

`BIP053-P3` addresses all four with one 2×3 capability grid (§4.2), two relations over it — **transfer** at binding points and **view** under type constructors (§4.3) — one viewpoint-adaptation table for reads and writes (§4.4), and one flow-checked gate on freezing (§4.5). Hand-enumerating 36 cells is not the design: the 6×6 matrix in §4.3 is *derived* from a one-line rule, and `CapabilityMatrixPropertyTestCase` checks the rule against the matrix.

### 4.2 `BIP053-D1`: The 2×3 Capability Grid

Every reference type in Babble carries a capability `(Mutability, Ownership)` in:

$$\{\,\texttt{const},\; \texttt{mut}\,\} \;\times\; \{\,\texttt{unique},\; \texttt{@BORROWED},\; \texttt{shared}\,\}$$

|               Ownership \ Mutability               |                                                                                  **`const`** *(`@CONST` — no writes through this reference; never written: it is what an absent `mut` means)*                                                                                   |                                                                                                                                                                                                **`mut`** *(`@MUTABLE` — writes allowed through this reference)*                                                                                                                                                                                                 |
|----------------------------------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **`unique`** *(`@UNIQUE` — sole owner, linear)*    | **`const unique`** *(written `unique T`)* — **sole-owned & deeply immutable.** Produced only by `freeze` (§4.5), so no other reference — mutable or immutable — reaches any node of its graph. Demotes to `const shared` when aliased or stored.                                | **`mut unique`** *(written `mut unique T`)* — **sole reference to the root.** Mutable privately even inside a pure function (`BIP007-D6`). Whether the *whole graph* is sole-owned is a flow fact tracked by `AliasHeap` (§4.5, §5). Frozen with `freeze`; demotes to `mut shared`.                                                                                                                                                                             |
| **`@BORROWED`** *(frame-local loan, non-storable)* | **`const @BORROWED`** *(written `T` in parameters, returns and annotated locals)* — **read-only call-scoped view.** Accepts any of the 6 capabilities: no writes go through *this* reference and it cannot escape. It promises nothing about writes through *other* references. | **`mut @BORROWED`** *(written `mut T` in parameters, returns and annotated locals)* — **call-scoped mutable loan** with `BIP007-D9`'s shallow call-site exclusivity (no other argument of the same call names the same object or an overlapping path). That check catches mistakes but guarantees no deep non-aliasing: `p.a` and `p.b` count as disjoint even in `Pair(x, x)` (§5.3); deep disjointness comes only from `unique`. Cannot escape past the call. |
| **`shared`** *(`@SHARED` — storable, may escape)*  | **`const shared`** *(written `T` in stored positions; `shared T` elsewhere)* — **deeply immutable shared reference.** No `mut` reference anywhere reaches its graph (Pony `val`, retired `frozen T`).                                                                           | **`mut shared`** *(written `mut T` in stored positions; `mut shared T` elsewhere)* — **aliased mutable reference.** Multiple mutable aliases may coexist; can never become `const shared`.                                                                                                                                                                                                                                                                      |

### 4.3 `BIP053-D1`, `BIP053-D2`: Two Relations — Transfer and View

The grid carries **two different relations**, used in different places. Conflating them is unsound: a consuming conversion (a move, a demotion, a freeze) changes the source binding, so it cannot be applied *in place* to the elements of a container or to the slots of a function type.

#### 4.3.1 Transfer (`⇒`): Binding Points

Transfer applies wherever a value is handed to a new binding: argument → parameter, `return` or result expression → return slot, initializer → annotated local, right-hand side → field / collection element / global, and the branch results of `if` / `match` / `try` (§4.3.3). With the ownership order `unique ≤ shared ≤ @BORROWED` (unchanged from `BIP044` §4.1), its **implicit** part is one rule:

$$s \Rightarrow t \iff \mathrm{own}(s) \le \mathrm{own}(t) \;\wedge\; \Big(\mathrm{mut}(s) = \mathrm{mut}(t) \;\vee\; \big(\mathrm{mut}(s) \wedge t = \texttt{const @BORROWED}\big)\Big)$$

Its **explicit** part is one built-in: `freeze` turns `mut unique` into `const unique` (and therefore, by demotion, into `const shared`), under the deep-uniqueness gate of §4.5. In other words: *a reference only drops `mut` into a read-only loan, or by being frozen.* `mut shared ⇒ const shared` is ❌ (`BIP053-D2`) because it is neither.

Each ✅ also says what happens to the **source binding**:

|      Kind      |                                                                                Meaning                                                                                |
|----------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **M** — move   | Source invalidated (`@MOVED`); a named binding needs an explicit `move(x)`, as today (`BIP007`).                                                                      |
| **D** — demote | Source stays live, retyped irreversibly with the target's capability (today's `unique → shared` demotion).                                                            |
| **L** — loan   | Source stays live with its capability. While the loan — or any `@BORROWED` value returned through it (§4.6) — is live, the source cannot be moved or frozen.          |
| **C** — copy   | Both bindings live with the same capability.                                                                                                                          |
| **F** — freeze | Only through `freeze` (§4.5): implicit on a temporary (a fresh expression result, which no binding names), `freeze(move(x))` on a named binding. The source is moved. |

#### Derived 6×6 Transfer Matrix (`Source ⇒ Target`)

Row = **source capability** (what the caller/expression produces), column = **target capability** (what the parameter, return slot, local, field, or collection slot expects):

|    Source \ Target    | `const unique` (`unique T`) |             `mut unique` (`mut unique T`)              |                                    `const @BORROWED`                                     |                                                                                                       `mut @BORROWED`                                                                                                       |                    `const shared`                    |              `mut shared`               |
|-----------------------|-----------------------------|--------------------------------------------------------|------------------------------------------------------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|------------------------------------------------------|-----------------------------------------|
| **`const unique`**    | ✅ **M**                     | ❌ *(`const` never becomes `mut`)*                      | ✅ **L**                                                                                  | ❌ *(`const` never becomes `mut`)*                                                                                                                                                                                           | ✅ **D** *(source becomes `const shared`)*            | ❌ *(`const` never becomes `mut`)*       |
| **`mut unique`**      | ✅ **F** *(gated by §4.5)*   | ✅ **M** *(target slot requires deep uniqueness, §4.5)* | ✅ **L**                                                                                  | ✅ **L** *(stays `mut unique` only if the callee is hermetic and its `CallContract` stores nothing non-unique into the argument's graph (`BIP007-D6`); otherwise the caller's node demotes to `LOCAL_FRESH` (§5.3 rule 10))* | ✅ **F** then **D** *(gated by §4.5)*                 | ✅ **D** *(source becomes `mut shared`)* |
| **`const @BORROWED`** | ❌ *(not the owner)*         | ❌ *(not the owner)*                                    | ✅ **L** *(re-borrow)*                                                                    | ❌ *(`const` never becomes `mut`)*                                                                                                                                                                                           | ❌ *(cannot escape the frame)*                        | ❌ *(cannot escape the frame)*           |
| **`mut @BORROWED`**   | ❌ *(not the owner)*         | ❌ *(not the owner)*                                    | ✅ **L** *(read-only re-borrow: no writes through the callee's reference — not a freeze)* | ✅ **L** *(re-borrow, shallow call-site exclusivity)*                                                                                                                                                                        | ❌ *(cannot escape the frame)*                        | ❌ *(cannot escape the frame)*           |
| **`const shared`**    | ❌ *(aliased)*               | ❌ *(aliased)*                                          | ✅ **L**                                                                                  | ❌ *(`const` never becomes `mut`)*                                                                                                                                                                                           | ✅ **C**                                              | ❌ *(`const` never becomes `mut`)*       |
| **`mut shared`**      | ❌ *(aliased)*               | ❌ *(aliased)*                                          | ✅ **L** *(read-only loan: other aliases may still write during the call)*                | ✅ **L** *(shallow call-site exclusivity only (`BIP007-D9`): aliases reachable through globals, fields, or closures remain)*                                                                                                 | **❌ (LOAD-BEARING: live mutable aliases may exist)** | ✅ **C**                                 |

`CapabilityMatrixPropertyTestCase` checks exhaustively that this table, the rule above, and `Capability.transfer(source, target)` agree, and that every ✅ carries exactly one kind.

#### 4.3.2 View (`≤:`): Under Type Constructors

No binding changes hands under a type constructor, so nothing can be moved, demoted, or frozen there. The view relation keeps only the loans:

$$s \le: t \iff s = t \;\vee\; \big(\mathrm{own}(t) = \texttt{@BORROWED} \;\wedge\; (\mathrm{mut}(s) = \mathrm{mut}(t) \vee \neg\,\mathrm{mut}(t))\big)$$

- **Container element capabilities** are compared **invariantly** under a `mut` container, and by `≤:` under a `const @BORROWED` container — read-only covariance, exactly like data-type variance (`BIP044` §3.2, Bridge 5). Element positions are stored positions (§4.7), so an element capability is always `const shared` or `mut shared`; an element written `const @BORROWED` under a `const @BORROWED` container means "either stored capability", read through §4.4.
- **Function types** compare their *slots* by transfer, because every call is a binding point: `fn (p: Cp, ...): Cr` is a subtype of `fn (p: Cp', ...): Cr'` iff every `Cp' ⇒ Cp` (contravariant) and `Cr ⇒ Cr'` (covariant), using the implicit rule only. This reproduces `BIP044` §4.1: `fn (x: T) <: fn (shared x: T)` because `const shared ⇒ const @BORROWED`, and `fn (): unique R <: fn (): R` because `mut unique ⇒ const @BORROWED`.

#### 4.3.3 Joins

Branch results (`if`, `match`, `try`) and `var` reassignments join their capabilities in the implicit transfer order: $a \sqcup b$ is the least $t$ with $a \Rightarrow t$ and $b \Rightarrow t$. It always exists, with `const @BORROWED` at the top, and never freezes:

|                                                               `⊔`                                                               |      Result       |
|---------------------------------------------------------------------------------------------------------------------------------|-------------------|
| `const unique ⊔ const shared`                                                                                                   | `const shared`    |
| `mut unique ⊔ mut shared`                                                                                                       | `mut shared`      |
| `mut @BORROWED ⊔` (`mut unique` or `mut shared`)                                                                                | `mut @BORROWED`   |
| any pair of different mutabilities (`const unique ⊔ mut unique`, `const shared ⊔ mut shared`, `mut unique ⊔ const shared`, ...) | `const @BORROWED` |
| anything `⊔ const @BORROWED`                                                                                                    | `const @BORROWED` |

So `if c then mutSharedBox else constSharedBox` is a `const @BORROWED Box`: readable, not storable, and the storing site's diagnostic names the join.

### 4.4 Viewpoint Adaptation: Field and Element Reads and Writes

Reading `x.f` (or an element of `x`) yields `cap(x) ▷ cap(f)`. Stored positions are only ever `const shared` or `mut shared` (§4.7), so the table is complete:

| Base `x` \ field or element `f` | `const shared` *(or deeply immutable)* |   `mut shared`    |
|---------------------------------|----------------------------------------|-------------------|
| `const unique`                  | `const shared`                         | `const shared`    |
| `const shared`                  | `const shared`                         | `const shared`    |
| `const @BORROWED`               | `const shared`                         | `const @BORROWED` |
| `mut unique`                    | `const shared`                         | `mut shared`      |
| `mut @BORROWED`                 | `const shared`                         | `mut shared`      |
| `mut shared`                    | `const shared`                         | `mut shared`      |

- A `const shared` field is deeply immutable whatever reaches it, so it reads as `const shared` through any base and may escape.
- Through `const unique` or `const shared`, a `mut shared` field reads as `const shared`. This is sound **only because of §4.5**: when the base was frozen, `AliasHeap` proved that nothing outside its graph reached that field's target, so after the freeze no `mut` reference reaches it.
- Through `const @BORROWED`, the base may be `mut shared` elsewhere, so a `mut shared` field only yields a read-only view.
- Through a `mut` base, a `mut shared` field yields `mut shared`: the field already declares its target shared. Reading it out of a `mut unique` base demotes the target node to `SHARED`, and the base node to `LOCAL_FRESH`, in `AliasHeap`, so the base can no longer be frozen or moved into a `unique` slot.
- **Writes** `x.f = e` need a `mut` base and `e ⇒ cap(f)`. Writing a value that is not deeply unique into a `mut unique` base's graph demotes the base node to `LOCAL_FRESH` (`BIP053-D7`), which §4.5 then refuses to freeze. This is Babble's counterpart of Pony's rule that only sendable values may be written into an `iso`: Pony enforces it statically, Babble enforces it at the freeze.
- Receivers are bases like any other: `this` is `const @BORROWED` by default, `mut @BORROWED` under `fn mut`, `const shared` under `fn shared`, and `mut shared` under `fn mut shared`.

### 4.5 `BIP053-D3`: `freeze` and the Deep-Uniqueness Gate

The static capability `mut unique` means *this binding is the only reference to the root*. Whether every node of the graph is sole-owned is a **flow fact**: `AliasHeap`'s `Ownership.UNIQUE` vs. `LOCAL_FRESH` vs. `SHARED` (§5), exactly as `Reachability.Origin.unique` / `shallow` decide it today (`BIP044` §4.2–§4.3). Two places need the deep fact, and both check it on `AliasHeap`:

1. **Freezing** (`mut unique ⇒ const unique`, cell **F**): requires `isDeeplyUnique(H, x)` (§5.3 rule 7): every node reachable from `x` outside frozen subgraphs is `UNIQUE`, and none is captured by a live closure. Otherwise: `Error: Cannot freeze h: field current reaches a shared mutable Box`.
2. **Transferring into a `unique` slot** (a `unique T` or `mut unique T` parameter, a `: unique T` or `: mut unique T` return): requires the same, so a callee may rely on its `unique` parameters being deeply sole-owned (seeded `UNIQUE` in its own `AliasHeap`, §5.3) — today's rule (`BIP044` §4.2) restated on `AliasHeap`.

Hence `const unique` and `const shared` always describe graphs that no `mut` reference reaches (§4.8). **This is why `BIP053-P2` (`AliasHeap`) lands before `BIP053-P3`** (§7).

```babble
def freeze of T = fn (t: mut unique T): unique T -> ( move(t) )
```

- `freeze(move(x))` consumes a named `mut unique T` and returns `unique T` (`const unique`). A temporary freezes implicitly where a `const` owning slot expects it — `Holder(fixed: Box(0))` stores a frozen `Box` without writing `freeze` — under the same gate. Requiring `freeze(move(x))` on named bindings keeps the invalidation of `x` visible where it happens instead of surfacing later as a "`x` was frozen" error.
- Because `const ⇒ mut` is ❌ in both relations, freezing is strictly **one-way**.
- `const unique` demotes to `const shared` (cell **D**) the moment it is aliased, stored, or returned as `: shared T`; the source binding stays live as `const shared` and loses its reuse eligibility.
- While held as `const unique`, the graph is sole-owned: `FbipReusePass`'s collection reuse (`list(from: move(xs))`, `BIP014-I4`), which today rejects `frozen` collections, becomes valid on `const unique` ones, and future `BIP050` Perceus RC can reuse or free the allocation with zero refcount traffic. For deeply immutable types `const unique` carries nothing (§4.9); their reuse stays a flow fact, as today.

### 4.6 Borrow Liveness for Returned Borrows

Returns default to `@BORROWED` (§4.7), so a borrow can outlive the callee's frame into the caller. Babble still has no lifetime parameters, but the checker must track **borrow liveness** — an intra-procedural, NLL-style check that return-through-borrow (`BIP016-D10`) already needs today, made explicit here as the **`BorrowLiveness`** rule. It combines two inputs: `Liveness`, a backward analysis over `TypedTree` that says which bindings are live at each point (also used to pin closures, §5.3 rule 9), and `AliasHeap`, which says what each live binding may reach:

- The returned value's `ValueRef` is the `CallContract.ReturnRecipe` join of the argument and receiver nodes that may flow to the return (`BIP052`), so `AliasHeap` already knows that `v = id(u)` aliases `u`.
- While a live binding other than `x` reaches `x`'s root node through a `@BORROWED` value, `x` cannot be moved, frozen, or transferred into a `unique` slot. `Liveness` runs on `TypedTree`, which `BIP053-P1` delivers first, and lands with `AliasHeap` in `BIP053-P2` (§7).
- Call-site exclusivity (`BIP007-D9`) already uses `staticallyAliases` (§5.3), so passing `u` and a borrow derived from it as two arguments of one call, one of them `mut`, is rejected without a new rule: the borrow's `ValueRef` contains `u`'s own node, which even the shallow check sees.
- Writing through `u`'s own `mut` capability while a `const @BORROWED` `v` is live is allowed: `const @BORROWED` promises no writes *through `v`*, not immutability.

### 4.7 `BIP053-D4`: Uniform Surface Syntax & Position Defaults (No `readonly`, `borrow`, or `const` Keyword)

`BIP053-P3` introduces **no new keyword** and **retires the `frozen` keyword completely** (net keyword delta: `−1`). Mutability has one word, `mut`; its absence means `const` in every position. Neither `readonly`, `borrow`, nor `const` exists in surface syntax.

#### Grammar Summary (`Babble.g4`)

- Parameter & type capability prefix grammar (pure `SLL`, LL(1)/LL(2)):
  - `[mut] [unique | shared] Type` (canonical formatted order: `mut` before `unique` / `shared`, e.g., `mut unique T`, `mut shared T`).
  - `frozen` is removed from `typeAtom` and lexer keywords (`FROZEN` deleted).
  - Receiver modifiers on `fn`: `fn [mut] [shared]` (unchanged: default receiver is `const @BORROWED`; `fn mut` = `mut @BORROWED`; `fn shared` = `const shared`; `fn mut shared` = `mut shared`).
  - Return capability on `fn`: `: [mut] [unique | shared] ReturnType`.
- **No asymmetry:** `unique T` is an immutable sole owner (`const unique`) and `mut unique T` a mutable one, exactly as `shared T` and `mut shared T` are. Today `unique T` means a *mutable* sole owner (`BIP044` §4.1); `BIP053-P3` changes that and rewrites every `unique` that is mutated to `mut unique` (§4.12).
- **Diagnostics** name capabilities (`const @BORROWED Box`, `mut unique Box`, `const shared any`) rather than surface spellings, because the same spelling means different capabilities in different positions (bare `Box` is `const @BORROWED` in a parameter and `const shared` in a field).

#### Complete Position Defaults Table

Parameters, returns, and **annotated** locals read capability words the same way; stored positions differ only in what bare `T` means and in rejecting `unique`.

|                                                                    Position                                                                    |                                                                           Bare `T`                                                                            |      `mut T`       |               `shared T`                |            `mut shared T`             |                                               `unique T`                                               | `mut unique T` |
|------------------------------------------------------------------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------|--------------------|-----------------------------------------|---------------------------------------|--------------------------------------------------------------------------------------------------------|----------------|
| **Function / method parameter**                                                                                                                | `const @BORROWED T`                                                                                                                                           | `mut @BORROWED T`  | `const shared T`                        | `mut shared T`                        | `const unique T`                                                                                       | `mut unique T` |
| **Function / method return type**                                                                                                              | `const @BORROWED T`                                                                                                                                           | `mut @BORROWED T`  | `const shared T`                        | `mut shared T`                        | `const unique T`                                                                                       | `mut unique T` |
| **Annotated local** (`def x: ... = e` / `var x: ... = e`; `e` is transferred into it)                                                          | `const @BORROWED T`                                                                                                                                           | `mut @BORROWED T`  | `const shared T`                        | `mut shared T`                        | `const unique T`                                                                                       | `mut unique T` |
| **Unannotated local** (`def x = e` / `var x = e`)                                                                                              | **Inferred from `e`** *(`Box(1)` → `mut unique Box`; `freeze(move(b))` → `const unique Box`; a parameter → its capability; `var` reassignments join, §4.3.3)* | —                  | —                                       | —                                     | —                                                                                                      | —              |
| **Stored heap position** *(class/record field `def f: T` / `var f: T`, `list of T`, `array of T`, `set of T`, `map of (K, V)`, module global)* | **`const shared T`**                                                                                                                                          | **`mut shared T`** | `const shared T` *(redundant `shared`)* | `mut shared T` *(redundant `shared`)* | ❌ *(stored positions are never `unique`, as today — `BIP044` §6.2; owned fields are a non-goal, §1.2)* | ❌ *(same)*     |
| **Narrowing & `as` (`BIP053-D5`)**                                                                                                             | Source capability, or `const @BORROWED` when the runtime test cannot verify type arguments (§4.10)                                                            | —                  | —                                       | —                                     | —                                                                                                      | —              |

#### Type Parameters

Type variables range over **capability-free** data types. Each occurrence of a type variable takes its capability from its position, exactly like a concrete type name: in `def id of T = fn (x: T): T`, `x` is `const @BORROWED T` whatever `T` is instantiated with, and an explicit capability in a type argument of a generic *function* (`id of (mut Box)`) is rejected. A type argument in a stored element position of a generic *container or class* carries a stored capability (`list of mut Box`), and a signature may write one around a type variable (`fn (mut xs: list of mut T)`). A type variable instantiated with a deeply immutable type crosses modes (§4.9), so `id(42)` is a storable `int`.

#### Generic Container Capabilities (Outer vs. Element Capability)

Container mutability and element mutability compose through §4.3.2 and §4.4:

- Field `def xs: list of Box` = `const shared (list of (const shared Box))` — an immutable list of immutable `Box`es.
- Field `def xs: mut list of Box` = `mut shared (list of (const shared Box))` — a mutable list (can `.add`/`.clear`) whose elements are deeply immutable `Box`es (exact pattern of Argon's `HittableList`!).
- Field `def xs: mut list of mut Box` = `mut shared (list of (mut shared Box))` — a mutable list of mutable `Box`es.
- Param `fn (xs: list of Box)` = `const @BORROWED (list of Box)`, elements compared by `≤:` — accepts any `list of Box`, `mut list of Box`, `mut list of mut Box`, or `mut unique list of mut Box` for read-only traversal, is **covariant** in `Box` (`list of Dog <: list of Animal`), and reads elements through §4.4 (`const shared` elements as `const shared`, `mut shared` elements as `const @BORROWED`).
- Param `fn (mut xs: list of mut Box)` = `mut @BORROWED (list of (mut shared Box))` — invariant in element type and capability (prevents heap pollution).

#### Why Bare Returns Are Borrowed (and a Possible Relaxation)

A bare return type means `const @BORROWED`, exactly like a bare parameter, so every function whose result its callers keep must say so: `: shared T` or `: mut unique T` (24 return sites in `examples/raytracer/`, §4.12). The alternatives were rejected for now:

- **Bare return = `const shared`:** would need a way to spell borrowed returns, contradicting `BIP053-D4`'s "no `borrow` keyword".
- **Return capability inferred from the body** for non-exported, non-escaping functions (a fresh result → `mut unique`, a `const shared` result → `const shared`, a borrowed parameter → `const @BORROWED`), with exported functions, interface members, and function types keeping bare = `const @BORROWED`: this matches Babble's call-site parameter inference and would remove most of those annotations, but makes a signature's meaning depend on its body.

The inferred variant **may be considered in a future BIP** once `BIP053-P3`'s exact recount shows the annotation burden. It only removes annotations, so adopting it later breaks nothing.

#### Return-Through-Borrow Rule (Retiring `Bridge 3`)

When a function has a `@BORROWED` return type (`: Box` = `: const @BORROWED Box`, or `: mut Box` = `: mut @BORROWED Box`):

- **Inside the callee:** The returned expression may alias a `@BORROWED` parameter or `this` (or any value the transfer relation allows). Babble is GC'd/RC'd so there is no dangling; `@BORROWED` governs *aliasing and escape* only.
- **At the call site:** The returned value's `AliasHeap` nodes come from the `CallContract`'s `ReturnRecipe`, its static capability is **`const @BORROWED`** (or **`mut @BORROWED`**), and §4.6 keeps the borrowed-from bindings from being moved or frozen while it is live:
  - Storing that returned `const @BORROWED Box` into a field, collection, or `: shared Box` return → **rejected by transfer** (`const @BORROWED ⇒ const shared` and `⇒ mut shared` are ❌).
  - Mutating it → **rejected** (`const @BORROWED` allows no writes; `const @BORROWED ⇒ mut *` is ❌).
  - Passing it to another `const @BORROWED` parameter or reading a field (`get(b).value: int`) → **allowed**.
- **Consequence:** `Bridge 3`'s return-through-borrow smuggling gate (`EffectEscapeRules.containsFrozen`, `JavaCallLowering.frozenBorrowRecv`) disappears completely. Calling `unwrap(fb)` on a `const shared Box` returns `const @BORROWED Box` — it can never be mutated or laundered.

### 4.8 Soundness: the Deep-Immutability Invariant

**Invariant ($\mathcal{I}$):** *If a reference has capability `const unique` or `const shared`, then no live `mut` reference (`mut unique`, `mut @BORROWED`, or `mut shared`) reaches any node of its graph.*

**Proof**, by induction over evaluation steps — each way a reference can be created, read through, written through, or passed:

1. **Creating `const unique`:** only by **F** (`freeze`) or **M** from another `const unique`. §4.5 requires every node reachable from the frozen root to be `UNIQUE` — reached only through that root — and the root's binding is moved, so afterwards no reference, mutable or not, reaches the graph except the new `const unique` one.
2. **Creating `const shared`:** only by **D** from `const unique` (a graph already satisfying $\mathcal{I}$), **C** from `const shared`, a field read through a `const` owning base (case 4), or a deeply immutable value (no mutable state, §4.9). `mut shared ⇒ const shared` and `mut @BORROWED ⇒ const shared` are ❌, `mut unique ⇒ const shared` goes through **F**, and joins of mixed mutabilities yield `const @BORROWED` (§4.3.3).
3. **`mut` never comes from `const`:** not through transfer (`const * ⇒ mut *` is ❌ in all 9 cells), not through view (`≤:` only drops `mut`), not through the viewpoint table (a `const` base never yields `mut`, §4.4), and not through narrowing or `as` (§4.10).
4. **Reads:** through `const unique` / `const shared`, every field yields `const shared`, sound because by $\mathcal{I}$ its target is in a graph no `mut` reference reaches. Through `const @BORROWED`, only `const shared` fields yield `const shared`.
5. **Writes:** need a `mut` base; by $\mathcal{I}$ no `mut` base reaches a `const` graph, so frozen graphs are never written. A write that stores a non-unique value into a `mut unique` graph demotes its node to `LOCAL_FRESH`, which bars a later freeze (case 1).
6. **Calls:** arguments obey transfer. A callee that may store a non-unique value into a `mut @BORROWED` argument's graph says so in its `CallContract`, and a non-hermetic callee (`io`, or any callee that may write external state) is assumed to store `External` there; either way `CallTransfer` demotes the caller's node (`BIP007-D6`, `BIP052`, §5.3 rule 10), so an `io` callee cannot plant a global mutable object in a graph the caller later freezes. `unique` parameters receive deeply `UNIQUE` graphs (§4.5), so a callee's own freeze is sound.
7. **Closures:** a closure's capability is computed from its captures: capturing any `mut` reference, or writing any captured `var`, makes it `mut` (`mut unique` while fresh, `mut shared` once it escapes). Only a closure that captures `const shared` or deeply immutable values and writes no captured `var` can be `const shared`, so calling a `const` closure writes nothing reachable from it.
8. **External callees:** a call to Java applies the `CallContract` its provider supplies (§3), and the argument holds as long as that contract over-approximates the callee. With the **top contract** (`BIP054` §2), every reference argument must be transferable to `mut shared` and the result is a `mut shared` alias of anything, so no `const` reference ever reaches Java and nothing `const` comes back from it: the invariant holds without trusting anything about Java. Narrower contracts are `BIP054`'s pockets, and their soundness is `BIP054`'s obligation.
9. **Type parameters** are capability-free (§4.7), so instantiation cannot smuggle a capability.

The induction covers *Babble-visible* references. Java code that keeps aliases its axioms do not declare, or reaches objects through reflection, is outside the invariant, as today.

### 4.9 Mode Crossing (`ModalKindTable`)

If a Data Type `T` is **deeply immutable** (`ModalKindTable.isDeeplyImmutable(T)`), all 6 capability cells collapse to one equivalence class for checking purposes: any transfer is allowed, values are freely copied, returned, stored, or passed without moving, and capability words are diagnosed as redundant (matching today's `BIP007` rules for `mut int` or `unique string`).

`BIP053-P3` widens `isDeeplyImmutable` to follow the new defaults. Deeply immutable types are:

- the 9 core scalars, `null`, and `range of T`;
- stateless `object`s;
- types the external contract provider declares deeply immutable (§3: today, `immutable` Java classes with deeply immutable type arguments);
- `record`s whose fields are all `const shared` or deeply immutable. Under §4.7's defaults this means every record whose fields carry no `mut`. In `examples/raytracer/`, that includes `HitRecord` (`mat: Material`), `Scene` (`camera: Camera`), and the `Sdf*` records once their `frozen` is deleted;
- `class`es whose fields are all `def` (no `var`) and `const shared` or deeply immutable. Such an instance cannot change after construction: `BIP040-D7` assigns each `def` field exactly once and keeps `this` from escaping or being called before every field is assigned, and Babble has no class inheritance that could add a `var`. Under §4.7's defaults this means every class with no `var` and no `mut` field. In `examples/raytracer/` that is 13 of its 16 classes — all but `Rng` (`var seed`), `HittableList` (`var bbox` and a list it mutates), and `PpmSink` (a `mut java.lang.Appendable` field) — so `Sphere`, `Quad`, `Box`, `BVHNode`, `Translate`, `RotateY`, `Camera`, and the other geometry and backgrounds pass, return, and store with no capability words. Interface types (`Hittable`, `Material`) are not deeply immutable, because a mutable class may implement them (`HittableList implements Hittable`).

`const unique` therefore carries no reuse information for these types.

### 4.10 `BIP053-D5`: Narrowing and `as` Keep the Source Capability

A capability is a static property of the reference being narrowed and is never erased, so narrowing does not need to forget it. Only *type arguments* may be unverifiable at runtime:

- **The runtime test verifies the whole narrowed data type** (a non-generic class, record, object, or interface, or a generic type whose type arguments are all checked at runtime or are `any?`): the narrowed binding **keeps the source's capability**. With `x: mut shared any`, `if x is Box then x.val = 1` works (`x: mut shared Box`); with `x: const shared any`, `if x is Box then store(x)` works (`x: const shared Box`).
- **The test cannot verify type arguments** (erased generics such as `list of string`, JVM-covariant arrays such as `array of string?` — an `array of string` passes the test, and `x.set(0, null)` would pollute it): the narrowed binding is **`const @BORROWED`**. A covariant read-only view is the only sound typing — writing would pollute the heap, and storing the binding under the narrowed type would let a later writer pollute it.
- **`match`** type patterns (`case def a: array of string? then ...`) follow the same two rules.
- **`x as T`** follows the same two rules too. A capability written in an `as` target must be reachable from the source by `≤:`, so `as` never adds `mut` and never changes ownership: `x as mut Box` with `x: const shared any` is rejected (`Error: Cannot cast const shared any to mut Box`).
- **`EffectFlowState.readOnlyNarrowedKeys` is deleted completely.**

*(Note on `any`: `any` obeys the same grid. Stored `any` fields default to `const shared any`, and a `mut shared Box` cannot widen to `const shared any` (`mut shared ⇒ const shared` is ❌) — it widens to `mut shared any`. There is no `frozen any` parallel top lattice, and today's `any? | frozen any` unions in `builtins.ba` become plain `any?`.)*

### 4.11 Worked Babble Examples

#### Example 1 — Identity Functions (`id` and `idMut`)

```babble
;; Read-only borrowed identity: accepts every capability
def id of T = fn (x: T): T -> ( x )

;; Caller:
def u = Box(1)                    ;; mut unique Box (inferred)
def v = id(u)                     ;; const @BORROWED Box (aliases u, §4.6)
u.val = 2                         ;; OK: v promises no writes through v, not immutability
;; v.val = 3                      ;; ERROR: cannot mutate const @BORROWED Box
;; def s: shared Box = v          ;; ERROR: cannot transfer const @BORROWED Box to const shared Box
;; def w = freeze(move(u))        ;; ERROR while v is live: u is borrowed by v (§4.6)

;; Storable immutable identity: accepts const shared, const unique (demoted), or a frozen temporary
def idShared of T = fn (shared x: T): shared T -> ( x )

;; Mutable borrowed identity: preserves mutability within the frame (shallow call-site exclusivity)
def idMut of T = fn (mut x: T): mut T -> ( x )

;; Mode crossing: for deeply immutable T (int, Vec3), id(42) returns a freely storable int
def n: int = id(42)               ;; OK: int crosses all 6 capability cells
```

#### Example 2 — `Holder` Getters & `list.get`

```babble
def Holder = class (
    def fixed: Box                ;; stored default: const shared Box (deeply immutable)
    var current: mut Box          ;; stored explicit mutable: mut shared Box
) (
    ;; const @BORROWED this ▷ const shared field = const shared: freely storable by callers
    def getFixed = fn (): shared Box -> ( this.fixed )

    ;; const @BORROWED this ▷ mut shared field = const @BORROWED: a read-only loan
    def peekCurrent = fn (): Box -> ( this.current )

    ;; mut @BORROWED this ▷ mut shared field = mut shared: the field is already shared,
    ;; so the caller gets an ordinary shared mutable reference (no exclusivity is claimed)
    def editCurrent = fn mut (): mut shared Box -> ( this.current )
)

;; Core list.get follows §4.4:
;; on a const @BORROWED list: const shared elements → const shared, mut shared elements → const @BORROWED
;; on a mut list of mut T: mut shared T
```

#### Example 3 — `freeze`, `const unique` Reuse, and Demotion

```babble
def buildScene = fn (): unique list of int -> (
    def xs = list of int ()       ;; mut unique list of int (inferred)
    xs.add(1)
    xs.add(2)
    freeze(move(xs))              ;; AliasHeap proves xs deeply UNIQUE → const unique list of int
)

def s1: unique list of int = buildScene()
def r = list(from: move(s1))      ;; FbipReusePass may reuse s1's storage in place
def s2: unique list of int = buildScene()
def s3: shared list of int = s2   ;; D: s2 demotes to const shared and stays usable
def s4: shared list of int = s2   ;; C: freely shared, no mutable alias anywhere
```

#### Example 4 — `BIP043` (`Send` / `Sync`) Simplification

With `frozen` retired:

- `const shared T` (where `T <: Send`, i.e., `ModalKindTable.PORTABILITY`) is **automatically `Sync`** (no mutable alias exists, so it is safe to share across threads with no synchronization).
- `mut unique T` (where `T <: Send` and the graph is deeply `UNIQUE`) can be moved across `parallel (...)` branches or lent as scoped `const @BORROWED T` across a structured join.
- `mut shared T` is `!Sync` unless backed by synchronized interior mutability (`AtomicInteger`, `ConcurrentHashMap`).
- Hierarchy 1 no longer has a parallel `frozen any` sub-lattice, making `BIP044`'s Data Type lattice a single unified bounded lattice from `nothing` to `any?`.

### 4.12 Migration in the Same Change & Codebase Audit

Making stored positions default to `const shared`, making returns default to `const @BORROWED`, making `unique T` immutable, and retiring `frozen` are deliberate breaking changes. Under the compatibility policy (§1.2), `BIP053-P3` makes them outright and migrates every Babble file of the repository in the same change, with no deprecation period and no dual syntax. The counts below come from `grep` on `master` (post-PR #277). They are upper bounds on the edits: `BIP053-P3` starts by recounting them exactly with the type checker.

|               Codebase Area                |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         Current Usage                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                          |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                      Migration Action in `BIP053-P3`                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                       |
|--------------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **`examples/raytracer/`** (29 `.ba` files) | **`32` `frozen`** across 5 files (`sdf_ops.ba`: 20, `triceratops.ba`: 8, `sdf_cube.ba`: 2, `aabb.ba`: 1, `raymarched_sdf.ba`: 1); `0` calls to `freeze()`; `14` `class`es; `38` `record`s; `0` `fn shared` receivers; `9` `shared` parameters. **Return annotations:** most name deeply immutable types (scalars, `string`, `Vec3`, `AABB`, `Interval`, `Ray`, and records such as `HitRecord`, `Scatter`, `Scene`, `Sdf*` that become deeply immutable under §4.9). **`18`** name types that are not deeply immutable: `Material` 8 and `Hittable` 3 (interfaces), `java.awt.image.BufferedImage` 3, `any` 3, and `list of Hittable` 1; the 6 returning `Ellipsoid`, `Quad`, or `RoundCone` need nothing, since those `def`-only classes are deeply immutable (§4.9). **`7` annotated locals** hold a fresh mutable builder and then mutate it (`def world: HittableList = HittableList()` in 6 scenes, `def lights: list of AreaLight = list()` in the Cornell box). `6` already say `: unique` (`HittableList` 5, `Rng` 1). | Delete all **32 `frozen`** (`record (a: frozen Sdf, b: frozen Sdf)` → `record (a: Sdf, b: Sdf)`). Rewrite the 6 `: unique` returns to `: mut unique` (callers fill the `HittableList` and advance the `Rng`). Annotate the 18 returns of non-deeply-immutable types `: shared T` or `: mut unique T` where callers store the result (factories such as the `sample` lambdas returning `Material` and `BVHNode.build` returning `Hittable`). Borrowing getters such as `HittableList.get` stay bare. Mark mutable stored fields `mut` (`HittableList.items: mut list of Hittable`). Write mutable locals unannotated, since an annotated local reads like a parameter (§4.7) and a bare annotation makes it a read-only borrow on which `fn mut` methods are rejected: `def world = HittableList()` instead of `def world: HittableList = HittableList()`, `def lights = list of AreaLight ()`, and `Rng.forRow`'s `def rng = this(...)` instead of `def rng: Rng`. Hand the Cornell box's `lights` to `Camera` as `freeze(move(lights))`. Rewrite the `shared` parameters that only read or that store elements rather than the collection: `BVHNode.fromList(items: HittableList)` (it only reads, through `toList()`, so `worldList` is lent without a freeze), `BVHNode.build(items: list of shared Hittable)` (a borrowed list of frozen elements, which it stores in `BVHNode`s), `render_bridge.isRenderable(target: any?)`, and `png.ba`'s `scene: Scene` (a deeply immutable record needs no capability). The 2 storing parameters that remain `shared` (`HittableList.add`, `RoundCone.capsule`'s `mat`) receive frozen values: fresh geometry, frozen implicitly as temporaries, and material records. `scene.ppm` must stay byte-identical on JVM and Wasm 3.0. |
| **`src/main/java/org/babblelang/axioms/`** | **`6` `frozen`**, all in `builtins.ba` (`any? \| frozen any` unions on `print`, `println`, `affiche`, `afficherc`, `classof`, `same`). `freeze` itself is a runtime implicit (`Implicits`) that `TypeChecker` types specially.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                 | Collapse the six unions to `any?`. Type `freeze` as `fn (t: mut unique T): unique T` with the §4.5 gate. Java axioms change under [`BIP054`](bip054_java-interop-on-a-sound-core.md).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                      |
| **`src/test/batest/`**                     | **`395` `frozen`** across 47 `.batest.md` files; **`121` `fn shared` / `fn mut shared` receivers** across 20 files; **`107` `unique` parameters** and **`21` `: unique` returns**; plus mutable-class field and collection specs.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                              | Mechanical pass per suite: (1) `frozen T` → `T` in fields and collections, `shared T` in parameters and returns; (2) mutable stored fields and collections (`def b: Box`, `list of Box` mutated via `.val =`) → `mut Box` / `mut list of mut Box`; (3) `fn shared` methods called on mutable receivers → `fn mut shared` (`mut shared ⇒ const shared` is ❌); (4) returns of non-deeply-immutable types that callers store → `: shared T` / `: mut unique T`; (5) `unique` parameters and returns whose owner mutates the value → `mut unique T` (`unique T` is now immutable); (6) annotated locals initialized with a fresh mutable object and then mutated → unannotated, or `mut unique T`; (7) a new `src/test/batest/capabilities/` suite covering every cell of the transfer matrix, the view relation, joins, the viewpoint table, the freeze gate, borrow liveness, narrowing, and `as`.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                           |
| **Java interop**                           | Java returns of mutable classes stored in Babble fields or globals.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                            | Their stored positions must be written `mut T`: today's provider maps a Java return to `mut shared` (§3), and the stored default `const shared` rejects it. Everything else about Java is [`BIP054`](bip054_java-interop-on-a-sound-core.md).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                              |

---

## 5. `AliasHeap` (`BIP053-P2`): Points-To / Region Graph with Strong Updates

**Role.** `AliasHeap` is the **abstract heap** that `CoreEffectAnalyzer` carries through each callable body: a finite graph whose nodes are parameters, `this`, `External`, per-root `Region`s, and allocation sites; whose edges are fields and elements; with an ownership flag per node and a set of possible nodes per local binding. It is updated at every assignment, call, branch, and loop. Capabilities (§4) say what a *binding* may do; `AliasHeap` says what the *objects* are doing: which objects a value may point to, which parameter they came from, and whether anything else references them.

It is a data structure, not a checker: it reports no errors. The rules that report them query it:

|             Client              |                       Question asked of `AliasHeap`                        |                                Rule                                 |
|---------------------------------|----------------------------------------------------------------------------|---------------------------------------------------------------------|
| Effect inference                | Does this write change a parameter, `this`, or external state? (`owners`)  | `mut` parameters, `deepMutThis`, `pure` / `hermetic`                |
| Escape and return analysis      | What does this value expose? (`exposes`)                                   | Storing a borrowed parameter, `ReturnRecipe`, return-through-borrow |
| `freeze` and `unique` transfers | Is this whole graph sole-owned? (`isDeeplyUnique`)                         | §4.5, and therefore deep immutability (§4.8)                        |
| FBIP / Perceus reuse            | Is this collection still uniquely held?                                    | `FbipReusePass`                                                     |
| `mut` argument exclusivity      | Do these two arguments name the same object? (shallow `staticallyAliases`) | `BIP007-D9` bug catcher (§1.6)                                      |
| Call transfer                   | What may the callee have rewritten? (havoc)                                | §5.3 rule 10                                                        |
| `BorrowLiveness`                | Does a live borrow still reach this binding's object?                      | §4.6                                                                |

Borrow checking is therefore one client among seven, which is why the structure is not named after it (§1.6 explains why Babble has no Rust-style borrow checker at all).

### 5.1 Why Replace `Reachability.Origin` + `PathKey`?

Today [`Reachability.java`](../../src/main/java/org/babblelang/analysis/Reachability.java) (1,253 LOC) represents every expression's alias state as a flat 12-field `Origin` record (`Provenance self`, `Provenance elements`, `boolean shallow`, `boolean unique`, `boolean moved`, `Set<PathKey> directKeys`, `Set<PathKey> elementKeys`, `Map<String, Set<PathKey>> fieldPaths`, `CaptureInfo captures`, ...). PR #277 had to layer `Origin.withElementPaths`, `fieldPaths` `ANY_FIELD` propagation, and a stricter `deriveIndexed` guard onto this flat structure. That encoding breaks down in three recurring ways:

1. **No multi-hop heap structure:** Storing `b` into `a.x` and reading `a.x.y` collapses `directKeys` and `fieldPaths` into bounded-depth strings (`k = 3`) or wildcard `ANY_FIELD` summaries, losing which object owns which field when aliases merge across branches.
2. **No sound strong updates:** Writing `p.a = b; p.a = Box(4); swap(p.a, b)` cannot forget that `p.a` previously pointed to `b`, because flat provenance only unions (`|=`) into `p`'s field summary.
3. **Ad-hoc side-tables:** `fieldPaths`, `elementPaths`, and `CaptureInfo` were bolted onto `Origin`, duplicating graph edges inside every value copy rather than sharing one immutable/copy-on-write heap inside `EffectFlowState.FlowEnv` (while loop `break`/`continue` moved-`unique` tracking required adding `loopBreakEnvs`/`loopContinueEnvs` in PR #277, absorbed into `StructuredFlow<S>` in `BIP053-P1`).

### 5.2 `BIP053-D6` & `BIP053-D7`: `AliasHeap` Data Model

`AliasHeap` replaces `Reachability.Origin`, `PathKey`, and `Provenance` inside `EffectFlowState.FlowEnv` (100% ANTLR-free, 100% reflection-free, package-private in `org.babblelang.analysis`):

```mermaid
flowchart LR
    subgraph ENV["EffectFlowState.FlowEnv"]
        V1["local p -> ValueRef({Alloc#1}, moved=false)"]
        V2["local b -> ValueRef({Param#0}, moved=false)"]
        V3["local cb -> ValueRef({Clos#2}, moved=false)"]
    end

    subgraph HEAP["AliasHeap (NodeId -> HeapNode)"]
        N1["Alloc#1 (recent)\nOwnership.UNIQUE\nsummary=false"]
        N2["Param#0\nOwnership.SHARED"]
        R2["Region(Param#0)\nOwnership.SHARED\nsummary=true"]
        N3["Alloc#3 (recent)\nOwnership.UNIQUE\nsummary=false"]
        N4["Clos#2\nOwnership.LOCAL_FRESH\nCaptureInfo({Param#0, mut=false})"]
        EXT["External\nOwnership.SHARED\nsummary=true"]
    end

    V1 --> N1
    V2 --> N2
    V3 --> N4
    N1 -->|"field 'a'\n(strong update)"| N3
    N1 -->|"elements (*)"| N2
    N4 -.->|"captures"| N2
    N2 -->|"wildcard (*)"| R2
```

Parameters point to their own `Region`, never to `External` (§5.3 rule 1).

#### Exact Java 21 Record Definitions

```java
sealed interface NodeId {
    record Param(int index) implements NodeId {}
    record This() implements NodeId {}
    record External() implements NodeId {}            // globals, static fields, unknown heap
    record Region(NodeId root) implements NodeId {}   // every pre-existing object reachable from a Param/This root (summary)
    record FieldProj(NodeId root, String field, int depth) implements NodeId {} // path under a Param/This root, depth <= 3
    record AllocSite(int typedNodeId, boolean recent) implements NodeId {}       // recency: most recent object vs. all earlier ones
}

enum Ownership {
    /** Deeply sole-owned subgraph (fresh alloc or `unique` / `mut unique` param; may be frozen or returned `: unique`). */
    UNIQUE,
    /** Fresh local outer shell holding non-unique elements (replaces `Origin.shallow`). */
    LOCAL_FRESH,
    /** Potentially aliased / external / escaped object. */
    SHARED
}

record HeapNode(
        NodeId id,
        Ownership ownership,
        boolean summary,                              // stands for several runtime objects (disables strong updates)
        Map<String, Set<NodeId>> fields,              // exact field edges (f -> targets)
        Set<NodeId> wildcardFields,                   // unknown/dynamic field edges ("*")
        Set<NodeId> elements,                         // container/array element edges
        Map<Integer, Set<NodeId>> indexedElements,    // constant-index tracking (populated ONLY when UNIQUE & !summary)
        CaptureInfo captures                          // nullable; non-null on closure / bound-method nodes
) {
    /** Necessary for a strong update; §5.3 rule 4 adds the closure-pinning condition (rule 9). */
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

Let $H$ be the current `AliasHeap` and $r = \text{ValueRef}(S, m)$ be a value reference. Two principles shape the rules:

- **Only `UNIQUE` facts are load-bearing.** Every query that soundness rests on — `isDeeplyUnique` for `freeze` and `unique` transfers (§4.5), strong updates, `indexedElements` — involves a node the analysis owns outright. A deeply `UNIQUE` graph is a **tree** reachable only through its root, apart from frozen subgraphs (behind `const shared` fields and elements, or of deeply immutable types), which may be shared because nothing can write them: storing a `UNIQUE` value a second time demotes it (transfer **D**, §4.3.1), and a `unique` argument must pass `isDeeplyUnique` at the call site. Facts about `SHARED` nodes are conservative approximations or bug catchers, never guarantees.
- **Plain `mut` exclusivity stays shallow** (`BIP044` §4.4, `BIP007-D9`). It compares the argument nodes and their path names, so `p.a` and `p.b` count as disjoint even when they alias (`Pair(x, x)`). It catches mistakes; it is not a no-alias guarantee (rationale: §1.6), and nothing in §4.8's soundness argument relies on it. Deep disjointness comes only from `unique`.

1. **Parameters and `this`:**
   - A `unique` or `mut unique` parameter seeds `Param(i)` as `UNIQUE`, `summary = false`. Its graph is a tree (the caller proved `isDeeplyUnique`), so unknown fields materialize lazily as `FieldProj(Param(i), f, d)` nodes that are `UNIQUE` and pairwise disjoint objects; beyond depth 3 they collapse into `Region(Param(i))`, still `UNIQUE` but a summary.
   - Every other parameter, and `this`, seeds `Param(i)` / `This` as `SHARED`, with every unknown field and element pointing to `Region(root)` (`SHARED`, `summary = true`, all of its fields and elements pointing to itself). Under such a root, `FieldProj` nodes are **path names** for the shallow exclusivity check only: reading any field of a node under a non-`UNIQUE` root returns its own edges plus `Region(root)`, and writing one also adds the right-hand side to `Region(root).wildcardFields`. So `p.a` and `p.b` may alias for points-to purposes, as in `Pair(x, x)`.
   - Parameters never point to `External`. A pre-existing parameter object may be reachable from a global, but routing every parameter through one shared `External` node would make the deep reachable sets of any two parameters intersect, and reject every call with two parameters as `mut` arguments. `Region`s and `External` are distinct nodes; by the first principle, no soundness-relevant query depends on their being disjoint, because all of them are `SHARED`.
2. **Allocation — recency abstraction** (Balakrishnan & Reps, SAS 2006). An allocation site outside any loop has a single node `AllocSite(site, recent = true)`. Inside a loop, executing the allocation first **merges** `AllocSite(site, true)` into `AllocSite(site, false)` — redirecting every edge and `ValueRef` that pointed to it, with `summary = true` and the meet of both ownerships — then creates a fresh `AllocSite(site, true)` with `summary = false` and `Ownership.UNIQUE` (or `LOCAL_FRESH` if initialized with non-unique values or captures). The recent node always stands for exactly one runtime object, so strong updates on it are sound; every earlier iteration's object lives in the summary node. This replaces the earlier rule that set `summary` only when a site's node *changed* between iterations, which left an unchanged node a singleton while it stood for the objects of several iterations.
3. **Field read `readField(H, base, f)`:** returns $\bigcup_{n \in \text{base.nodes}} \big(H[n].\text{fields}[f] \cup H[n].\text{wildcardFields}\big)$, plus `Region(root(n))` for nodes under a non-`UNIQUE` root (rule 1), and lazily materializes `FieldProj` nodes up to depth 3.
4. **Field write `writeField(H, base, f, rhs)` (`BIP053-D7`):** the right-hand side is evaluated first (rule 8).
   - **Strong update:** if `base.nodes` is a singleton `{n}`, `H[n].allowsStrongUpdate()`, and `n` is not pinned by a live closure (rule 9): **replace** `H[n].fields[f] = rhs.nodes`. `n` stays `UNIQUE` if `rhs` is moved and deeply unique, frozen (`const shared`), or deeply immutable; otherwise it demotes to `LOCAL_FRESH`.
   - **Weak update** otherwise: **union** `H[n].fields[f] ∪= rhs.nodes` for every $n \in \text{base.nodes}$ (and into `Region(root(n))` under a non-`UNIQUE` root). If any base node is `SHARED`, every node reachable from `rhs.nodes` is demoted to `SHARED`.
5. **Indexed element read and element write:** as before, with the strong (`indexedElements`) cases subject to the same conditions as rule 4: singleton, `UNIQUE`, `!summary`, not pinned. `indexedElements` is cleared whenever a node leaves `UNIQUE`, becomes a summary, or is pinned.
6. **Branch join and loop widening:** pointwise join on `NodeId`: `ownership = meet(o1, o2)` (`UNIQUE > LOCAL_FRESH > SHARED`), `summary = s1 || s2`, set union on `fields`, `wildcardFields`, `elements`, `indexedElements` (dropped unless `UNIQUE && !summary`), and `CaptureInfo.merge`. A loop head's state is $X_{k+1} = X_k \sqcup F(X_k)$, so it rises monotonically even though `F` is not monotone (strong updates remove edges).
7. **Queries:**
   - **Roots.** Every node has a root: `root(Param(i)) = Param(i)`, `root(This) = This`, `root(External) = External`, `root(Region(r)) = root(FieldProj(r, ...)) = root(r)`, and `root(AllocSite(...)) = ⊥` (fresh).
   - `reachable(H, roots, shallow)`: standard BFS/DFS (`shallow == true` returns `roots` directly; otherwise it follows `fields`, `wildcardFields`, `elements`, and `captures`).
   - **What a value exposes** (escapes, `ReturnRecipe`, `returnParams`): `exposes(H, r) = { root(n) | n ∈ reachable(H, r.nodes, false) } \ {⊥}`. So `provenance(p.a)` contains `Param(i)`: the previous definition, `{ i | Param(i) ∈ R }` over a *downward* reachable set, missed every projection and region of the parameter it was read from.
   - **Whose state a write changes** (`mutParams`, `deepMutThis`, frame write owners, external writes): `owners(H, n) = {root(n)} ∪ { root(m) | n ∈ reachable(H, {m}, false) }` over every node `m` with a non-`⊥` root — *upward* reachability through reverse edges. Writing a fresh object that was stored into `p.a` therefore counts as mutating parameter `p`.
   - `staticallyAliases(H, a, aShallow, b, bShallow)`: `reachable(H, a.nodes, aShallow) ∩ reachable(H, b.nodes, bShallow) ≠ ∅`. Plain `mut` exclusivity (`BIP007-D9`) uses it shallow, comparing path names; deep queries are exact only when one side is `UNIQUE`, which is the only case soundness uses them for.
   - `isDeeplyUnique(H, r)`: every node of `reachable(H, r.nodes, false)` is `UNIQUE` and none is pinned by a live closure (rule 9), where the traversal does not enter frozen subgraphs (targets of `const shared` fields and elements, and values of deeply immutable types): by §4.8 nothing writes them, so sharing them breaks no uniqueness. This is the gate for `freeze` and for transfers into `unique` slots (§4.5).
8. **Exceptional edges:** strong updates make the heap *shrink* along a path, so the state at the end of a statement no longer over-approximates the states inside it. The state flowing into a `catch`, a `finally`, and the callable's exceptional exit is the join of the heap at **every may-throw point in evaluation order** — each call, operator, cast, `!`, indexed access, and `throw` — not the state at statement boundaries. `StructuredFlow<S>` exposes a `mayThrow(state)` hook that `CoreEffectAnalyzer` calls at each such `TypedExpr`. A throw while evaluating the right-hand side of `p.a = e` sees the heap before the write.
9. **Closures pin what they capture:** a closure or bound method whose captures reach node `n` holds a reference to `n` that does not appear in the code at the point of a later write. While such a closure value is live (`Liveness`, §4.6), `n` is **pinned**: no strong updates, no `indexedElements`, and `isDeeplyUnique` is false. Calling the closure applies its `CallContract` through `CallbackTransfer` against the *current* heap, resolving its captures at call time rather than at creation, and a closure that may assign a captured `var` re-reads that binding's `ValueRef` as the join of every value it may assign.
10. **Calls with `mut` arguments havoc their graphs:** after a call, the callee may have rewritten any field or element reachable from an argument passed `mut` (or from the receiver of `fn mut`). `CallTransfer` therefore turns every field and element edge of `reachable(arg)` into a weak edge that also points to `C`: the call's fresh results, whatever the `CallContract` says the callee stores there from the other arguments, and **`External` unless the callee is hermetic**. A node whose edges now reach a non-`UNIQUE` node demotes to `LOCAL_FRESH`. This restores `BIP007-D6`'s *hermetic* condition. Without it, an `io` callee taking `mut b: Box` could store a global mutable object into `b`'s graph while the caller kept `b` `UNIQUE` and then froze it — a `const` view of a live mutable object.

#### Finite-Height Convergence Proof

For any single Babble callable:

- The set of `NodeId`s is **finite and fixed** by the syntax of the callable: $|P|$ parameters + `This` + `External` + one `Region` per parameter and `this` + $2|A|$ allocation nodes (recent and summary per syntactic site) + bounded-depth ($k \le 3$) `FieldProj`s over finitely many declared field names $|F|$. Let $N$ be this finite node count.
- At a loop head, each `HeapNode` can only rise in: `ownership` (height 2: `UNIQUE → LOCAL_FRESH → SHARED`), `summary` (height 1: `false → true`), `fields`/`wildcardFields`/`elements` (subsets of the $N$ nodes), `indexedElements` (bounded by constant literal indices in the body), and `CaptureInfo` (finite `(mut, shallow)`-bucketed slots per `BIP052-D12`).
- Loop-head states form an ascending chain ($X_{k+1} = X_k \sqcup F(X_k)$, rule 6) in a finite-height product lattice, so every loop fixed-point iteration in `CoreEffectAnalyzer` **terminates** in finitely many steps (in practice 2–3), even though strong updates make the body's transfer function non-monotone.

### 5.4 Integration with `BIP052` & Tier 3 Laws

- `BIP052`'s `CallContract`, `CallTransfer.apply(...)`, and `CallbackTransfer` remain the exact call-site engine — they simply take `(AliasHeap, ValueRef)` instead of `Reachability.Origin`, making Step 4 (exclusivity), Step 5 (escapes/demotions, including rule 10's havoc), and Step 6 (`ReturnRecipe`, through `exposes`) direct queries on `AliasHeap`.
- Add a package-private Tier 3 white-box property suite **`AliasHeapPropertyTestCase`** testing:
  1. Join commutativity, associativity, idempotence, and monotonicity.
  2. Sound strong update (`p.a = b; p.a = Box(4)` drops `b` from `reachable(p)` on a recent, unpinned `UNIQUE` node).
  3. Weak-update fallback on summary, `SHARED`, multi-node, and pinned bases.
  4. `indexedElements` eviction on demotion, summarization, and pinning.
  5. Loop-head convergence on synthetic cyclic heaps, with strong updates in the body.
  6. Non-`UNIQUE` parameters: `p.a` and `p.b` may alias for points-to (`Pair(x, x)`), while shallow exclusivity still tells them apart.
  7. Two non-`UNIQUE` parameters passed as `mut` arguments are not reported as aliasing through `External`.
  8. `exposes(p.a)` contains `p`; `owners` of a fresh object stored into `p.a` contains `p`.
  9. A `catch` after `p.a = b; p.a = mayThrow(); ...` sees `b` among `p.a`'s targets.
  10. Recency: an allocation site in a loop whose node is unchanged between iterations still has its earlier objects in the summary node.
  11. Havoc: a `mut` argument passed to a non-hermetic callee is no longer `isDeeplyUnique` after the call; a hermetic callee with no stores keeps it `UNIQUE`.

---

## 6. `TypedTree` (`BIP053-P1`): Canonical Structured Tree Unifying All 5 Analyzers and `HirBuilder`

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
- Every `TypedExpr` carries `.type()` (and `.capability()` once `BIP053-P3` lands), so intra-pass typing reads `expr.type()` directly while building the canonical tree in one pass.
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

### 6.2 `BIP053-D8`: `TypedTree` Package & Node Inventory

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

Every `TypedExpr` carries `int nodeId()`, `Type type()`, `Capability capability()`, and `SourceSpan span()`. Because `BIP053-P1` lands before `BIP053-P3`, it ships without `capability()` and without the capability operand of `Narrow`; `BIP053-P3` adds both:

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
   - `CoreEffectAnalyzer` (replacing `EffectBodyWalker` and migrating its helpers `InitEffectAnalyzer`, `MatchEffectAnalyzer`, `OperatorAndLoopEffectAnalyzer`, `TryEffectAnalyzer`, and `CollectionEffectAnalyzer` onto `TypedTree`) → walks `TypedCallable.body` with `StructuredFlow` and `CallTransfer` (`BIP052`), still on `Reachability.Origin` until `BIP053-P2` replaces it with `AliasHeap`.
   - `AlgebraicTermExtractor` & `ScpTerminationExtractor` (replacing `EffectAstExtractors.java` and `ScpAstExtractor.java`, already split in PR #277) → walk `TypedCallable.body`.
   - `HirBuilder`, `HirDeclLowerer`, `HirCallLowerer`, `HirMatchLowerer` → consume `TypedProgramTree` directly instead of ANTLR `ParserRuleContext` + `ScopeAnalysis`!
4. **Architectural Lock-In & `BIP015` Synergy:**
   - Add `FieldInitAnalysis`, `EffectCallGraph`, `CoreEffectAnalyzer` (and its migrated effect helpers), `AlgebraicTermExtractor`, `ScpTerminationExtractor`, and the entire `org.babblelang.analysis.typed.*` package to `ArchitectureBoundaryTestCase.ANTLR_FREE_ANALYSIS_CORES`.
   - **Empty `HIR_BRIDGE_CLASSES`'s ANTLR exemption** (except `BabbleCompiler`'s top-level driver): `org.babblelang.ir.hir.*` becomes **100% ANTLR-free**!
   - When [`BIP015`](bip015_down-with-the-ants.md) later swaps or wraps ANTLR4, zero analyzers and zero HIR builders change — only the front-end typing/scope passes (`BlockScopes`, `TypeChecks`, `Resolver`, `TypeChecker`) see the parser AST.

---

## 7. Sequenced Implementation Plan (`BIP053-P1`–`BIP053-P3`)

The three phases land in numeric order, each on its own PR, green across all CI legs:

- **`BIP053-P1` (`TypedTree`) comes first.** `BIP053-P2` and `BIP053-P3` both change the effect walker heavily, and `BIP053-P1` replaces `EffectBodyWalker` with `CoreEffectAnalyzer`. Landing `TypedTree` first means `AliasHeap`, the freeze gate, and borrow liveness are written once, on `TypedTree`, instead of on a walker that is then deleted — and it removes the walker drift that causes `BIP032` parity escapes (§1.1) before the new soundness machinery is built. The price is that the largest phase delays the soundness work.
- **`BIP053-P2` (`AliasHeap`) lands before `BIP053-P3`:** the capability system's soundness rests on `AliasHeap`'s deep-uniqueness check at `freeze` and at `unique` transfers (§4.5); building `BIP053-P3` on `Reachability` first would mean writing that gate twice.
- **`BIP054-P1`** (declarative JDK axioms, formerly this BIP's first phase) is independent and can land at any time; the rest of [`BIP054`](bip054_java-interop-on-a-sound-core.md) builds on `BIP053-P3`.

```mermaid
flowchart LR
    P1["BIP053-P1\nCanonical TypedTree\n(5 Analyzers + HirBuilder\nANTLR-Free)"] --> P2["BIP053-P2\nAliasHeap Points-To Graph\n& Sound Strong Updates"]
    P2 --> P3["BIP053-P3\nUnified 2x3 Capabilities\n(Retire frozen, Bridge 3,\nreadOnlyNarrowedKeys)"]
```

### `BIP053-P1` — Canonical Structured `TypedTree` (5 Analyzers + `HirBuilder`)

- **Primary files:**
  - `[NEW]` `src/main/java/org/babblelang/analysis/typed/`: `TypedProgramTree.java`, `TypedTypeDecl.java`, `TypedCallable.java`, `TypedExpr.java`, `TypedPattern.java`, `StructuredFlow.java`
  - `[MODIFY]` `src/main/java/org/babblelang/analysis/TypeChecker.java`, `TypingPass.java`, `ExpressionTyper.java`, `CallableTyper.java`, `ExceptionTyper.java`, `MatchTyper.java`, `CallSolver.java` (emit `TypedExpr` / `TypedProgramTree` directly as the output of each `TypingPass`)
  - `[DELETE]` `src/main/java/org/babblelang/analysis/TypingResults.java`, `src/main/java/org/babblelang/analysis/TypedProgram.java` (superseded by `TypedProgramTree`)
  - `[MODIFY]` `FieldInitAnalysis.java`, `EffectCallGraph.java` (migrate to `TypedTree` + `StructuredFlow`)
  - `[NEW]` `CoreEffectAnalyzer.java` (replacing `EffectBodyWalker.java`), `AlgebraicTermExtractor.java` & `ScpTerminationExtractor.java` (replacing `EffectAstExtractors.java` and `ScpAstExtractor.java`), plus migrating `InitEffectAnalyzer.java`, `MatchEffectAnalyzer.java`, `OperatorAndLoopEffectAnalyzer.java`, `TryEffectAnalyzer.java`, and `CollectionEffectAnalyzer.java` onto `TypedTree`
  - `[MODIFY]` `src/main/java/org/babblelang/ir/hir/HirBuilder.java`, `HirDeclLowerer.java`, `HirCallLowerer.java`, `HirMatchLowerer.java` (consume `TypedProgramTree`; retire ANTLR imports from `org.babblelang.ir.hir.*`)
  - `[MODIFY]` `src/test/java/org/babblelang/tests/ArchitectureBoundaryTestCase.java` (lock all 5 analyzers + migrated effect helpers, `org.babblelang.analysis.typed.*`, and `org.babblelang.ir.hir.*` ANTLR-free)
  - `[MODIFY]` `docs/ARCHITECTURE.md`, `docs/design/bip036_compiler-simplification-and-god-class-splits.md`
- **Staging inside the phase:** (1) `TypeChecker` emits `TypedProgramTree` alongside `TypingResults`, with a parity check that both describe the same resolutions; (2) consumers move to `TypedTree` one at a time (`EffectCallGraph`, `FieldInitAnalysis`, the extractors, `CoreEffectAnalyzer`, then `HirBuilder`), each on its own green commit; (3) `TypingResults` and `TypedProgram` are deleted last.
- **Entry criteria:** Clean `origin/master`.
- **Exit criteria:** `TypingResults.java` and `TypedProgram.java` deleted (unified into `TypedProgramTree`); all five front-end analyzers (plus migrated effect helpers) and all of `org.babblelang.ir.hir.*` are 100% ANTLR-free and enforced by `ArchitectureBoundaryTestCase`; `EffectBodyWalker.java`, `EffectAstExtractors.java`, and `ScpAstExtractor.java` deleted; 100% behavioral, `HIR`/`wat` golden, and Argon `scene.ppm` parity; `-crib` coverage `>= 90%` + preemptive `BIP032` trials (`0` escapes); full `./src/tools/ci_gate.sh` green.

### `BIP053-P2` — `AliasHeap` Points-To / Region Graph with Strong Updates

- **Primary files:**
  - `[NEW]` `src/main/java/org/babblelang/analysis/AliasHeap.java` (`NodeId` including `FieldProj`, `Ownership`, `HeapNode`, `ValueRef`, transfer ops, `join`/`widen`, `reachable`, `staticallyAliases`, `isDeeplyUnique`, `provenance`)
  - `[MODIFY]` `src/main/java/org/babblelang/analysis/EffectFlowState.java`, `CallTransfer.java`, `CallbackTransfer.java`, `EffectEscapeRules.java`, `CoreEffectAnalyzer.java`
  - `[DELETE]` `src/main/java/org/babblelang/analysis/Reachability.java` (replaced by `AliasHeap.java` + `CaptureInfo` record)
  - `[NEW]` `src/main/java/org/babblelang/analysis/typed/Liveness.java` (backward liveness of bindings over `TypedTree`, through `StructuredFlow`; used for closure pinning here and by `BorrowLiveness` in `BIP053-P3`)
  - `[NEW]` `src/test/java/org/babblelang/analysis/AliasHeapPropertyTestCase.java`, `src/test/batest/soundness/alias_heap_strong_update.batest.md`
- **Entry criteria:** `BIP053-P1` merged (`AliasHeap` is built directly into `CoreEffectAnalyzer` on `TypedTree`).
- **Exit criteria:** `Reachability.Origin`, `PathKey`, and `Provenance` retired; strong field updates (`p.a = b; p.a = Box(4); swap(p.a, b)`) pass while summary, `SHARED`, pinned, and havocked updates remain strictly conservative; `AliasHeapPropertyTestCase` passes all lattice/monotonicity/convergence laws; `-crib` coverage `>= 90%` + preemptive `BIP032` trials (`0` escapes); full `./src/tools/ci_gate.sh` green.

### `BIP053-P3` — Unified 2×3 Reference Capability System

- **Primary files:**
  - `[MODIFY]` `src/main/antlr4/org/babblelang/parser/Babble.g4` (retire `frozen`; capability prefix `[mut] [unique | shared]`, no new keyword), `Formatter.java`
  - `[NEW]` `src/main/java/org/babblelang/analysis/Capability.java` (2×3 `Mutability × Ownership` value type, `transfer(source, target)` returning the cell's kind or `null`, `view(source, target)`, `join`, and viewpoint adaptation)
  - `[NEW]` `src/main/java/org/babblelang/analysis/BorrowLiveness.java` (the §4.6 rule: no move, freeze, or `unique` transfer of a binding while a live borrow reaches its object, from `Liveness` and `AliasHeap`)
  - `[MODIFY]` `src/main/java/org/babblelang/analysis/Type.java`, `TypeAlgebra.java`, `TypeVariance.java`, `ModalKindTable.java` (retire `Type.Frozen`; widen `isDeeplyImmutable` to records of `const shared` fields and to `def`-only classes; attach `Capability` to parameters, returns, fields, generic type arguments, locals; remove parallel `frozen any` lattice)
  - `[MODIFY]` `src/main/java/org/babblelang/analysis/TypeChecker.java`, `ExpressionTyper.java`, `CallableTyper.java`, `MatchTyper.java`, `Narrowing.java` (position defaults, capability-preserving narrowing and `as`, `freeze` → `const unique T` gated by `AliasHeap`, borrow liveness)
  - `[MODIFY]` `src/main/java/org/babblelang/analysis/CoreEffectAnalyzer.java`, `EffectFlowState.java`, `EffectEscapeRules.java`, `JavaCallLowering.java` (delete `Bridge 3` gates, `containsFrozen`, and `readOnlyNarrowedKeys`), and the `org.babblelang.analysis.typed` nodes (`TypedExpr.capability()`, `Narrow` capability)
  - `[MODIFY]` `src/main/java/org/babblelang/axioms/builtins.ba`, `src/main/java/org/babblelang/axioms/**/curated.ba`, `examples/raytracer/**/*.ba`, `src/test/batest/**/*.batest.md`, plus `[NEW]` `src/test/batest/capabilities/capability_matrix.batest.md` and `CapabilityMatrixPropertyTestCase.java`
  - `[MODIFY]` `docs/design/bip044_babble-hierarchies.md`, `README.md`, `docs/ARCHITECTURE.md`
- **Entry criteria:** `BIP053-P2` merged (`AliasHeap.isDeeplyUnique` gates `freeze` and `unique` transfers, §4.5).
- **Exit criteria:** `frozen` keyword and `Type.Frozen` completely deleted; `readOnlyNarrowedKeys` and `Bridge 3` deleted; pure-`SLL` `ParserGrammarTestCase` green; `CapabilityMatrixPropertyTestCase` checks exhaustively that the transfer rule, the derived 6×6 matrix and its move/demote/loan/copy/freeze kinds, the view relation, joins, and the viewpoint table agree, and `.batest.md` specs cover every cell, the freeze gate, borrow liveness, narrowing, and `as` (`>= 90%` coverage via `-crib`); preemptive `BIP032` campaign (`0` escapes); Argon `examples/raytracer/raytracer_ppm.ba` renders `scene.ppm` byte-for-byte identically on JVM and Wasm 3.0; full `./src/tools/ci_gate.sh` green.

---

## 8. Cross-Phase Verification Protocol

Every phase (`BIP053-P1`–`BIP053-P2`) follows the repository's mandatory verification bar (`AGENTS.md`):
1. **Unit & boundary gates:** `mvn -q test -PO2 -Dtest=ArchitectureBoundaryTestCase,RuntimeBoundaryTestCase,ParserGrammarTestCase,AxiomsTestCase` plus phase-specific Tier 3 property suites (`CapabilityMatrixPropertyTestCase`, `AliasHeapPropertyTestCase`, `CallTransferPropertyTestCase`, `EffectLatticePropertyTestCase`).
2. **`-crib` coverage hill-climbing (`BIP041`):** Build (`mvn -q package -DskipTests`), start `-crib`, and drive every newly added or modified class to **`>= 90%` line and branch coverage** via `.batest.md` specs + Java unit tests for unreachable lattice combinations.
3. **Preemptive `BIP032` adversarial trials:** Run targeted red-team trials across `interpret`, `-O0`, `-O1`, `-O2`, and `wasm-O1`/`wasm-O2` trying to break the phase's invariants (capability laundering through transfer, view, viewpoint adaptation, the freeze gate, borrow liveness, narrowing, and `as`; erased narrowing, strong-update aliasing across loops, throws, closures, and `io` calls, `TypedTree` desugaring edge cases); remediate every escape at its root cause before merging and commit each counterexample under `src/test/batest/soundness/`.
4. **Full CI parity & Argon golden:** `./src/tools/ci_gate.sh` (all 11 parallel jobs, 6-scope JaCoCo gate, `-format -check`, Spotless, file-size audit) and byte-identical `examples/raytracer/assets/scene.ppm` on JVM and WebAssembly 3.0.
