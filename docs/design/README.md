# Babble Improvement Proposals (BIPs)

Design documents and language proposals for Babble, numbered in the order they were created. This page indexes them, records which milestones delivered them, and sequences what remains. The details live in each BIP.

## Conventions

Items inside a proposal carry stable identifiers prefixed by its number:

- **`BIP###-Q#`**: an open question. Settling it gives a decision.
- **`BIP###-D#`**: a decision. When it settles an earlier question, both are cited (`BIP005-Q1` → `BIP005-D1`, or across BIPs, `BIP001-Q1` → `BIP003-D1`).
- **`BIP###-P#`**: a **planned** feature or implementation phase (sub-phases take a letter: `BIP###-P0a`).
- **`BIP###-I#`**: an **implemented** one.

Always write identifiers in full (`BIP031-I2`, not `P2`) so they stay searchable. When a planned phase lands, rewrite every reference to it across the repository, from `BIP###-P#` to `BIP###-I#`, with the script:

```bash
python3 src/tools/mark_bip_implemented.py --dry-run --diff BIPNNN-P1..P3   # preview
python3 src/tools/mark_bip_implemented.py BIPNNN-P1 BIPNNN-P2              # apply
python3 src/tools/mark_bip_implemented.py --list-planned                    # what remains
```

It handles single references, sub-phases, ranges (splitting them when only part is promoted) and lists sharing a prefix, and leaves Java identifiers such as `Bip020P1PlainClassesTestCase` alone.

**`RM###`** milestones group work from several BIPs into one delivery. Outside this page, only **implemented** milestones may be mentioned, except in the commit or PR description that implements a milestone. Everywhere else (code, tests, other docs and BIPs, unrelated commits and PRs), refer to `BIP###` / `BIP###-P#` / `BIP###-I#` / `BIP###-D#` instead, so the future part of the roadmap can be merged, split or reordered freely.

## Where Babble stands

- **Execution:** a tree-walking interpreter (the reference implementation) and a compiler to JVM bytecode through a unified typed `HIR` (`-O0`, `-O1` default, `-O2` with `HirSccpPass`, dominator-scoped `HirAeGraphPass`, and E-graph `PipelineRewritePass`), ahead-of-time jars (`babblec`), and WebAssembly 3.0 (`-O1` and `-O2`), all over a `java.base`-only runtime.
- **Language:** classes, `record`s, objects and interfaces with dedicated `init` constructors (`BIP040`) and two-way Java interop; modules; `for` loops with `break` and `continue`; `try`/`catch`/`finally`; expression-oriented `match` pattern matching with exhaustiveness and destructuring; optional, named, variadic and overloaded arguments; self tail calls; immutable `def` and mutable `var`; multiline and raw strings.
- **Types:** mandatory static typing with nullables (`T?`, `T!`), unions, intersections, generics, aliases and flow-sensitive narrowing, over nine core scalars, five core collections, `array of T` and covariant `range of T` (`lo..hi`, `lo..<hi`, floored `mod` and `//`).
- **Effects:** inferred, pure-by-default effects and algebraic properties, ownership (`unique`, `frozen`), termination checking, and curated or bytecode-inferred axioms for Java code.
- **Tooling:** an interactive mode, a formatter, and `.batest.md` specifications run in every mode, with IR goldens and a coverage gate of at least 80% of lines and branches.

## BIP index

### Implemented

| BIP | Title | Date | Landed in | Summary |
|---|---|---|---|---|
| **BIP001** | [Compiling Babble to JVM bytecode](bip001_bytecode-compiler.md) | 2026-10-11 | `RM001`, `RM003` | The ASM compiler, then typed unboxed code and static dispatch, and JVM interfaces. Its CLI landed as `BIP006-I4`–`I6`; the Maven goal is in the backlog (`BIP006-D8`). |
| **BIP002** | [The Babble object model](bip002_object-model.md) | 2026-10-11 | `RM003`, `RM006` | Classes, `record`s, objects, interfaces with default methods, and two-way Java interop. |
| **BIP003** | [The type system](bip003_type-system.md) | 2026-10-24 | — | Superseded by `BIP008`, except the runtime checks of `BIP003-D9` at `as` casts and Java boundaries. Structural object types (§6) are in the backlog. |
| **BIP004** | [The interactive mode](bip004_repl.md) | 2026-11-10 | — | Nested session scopes with per-input inference, line editing, history, completion, `:load` and `:type`. |
| **BIP005** | [Modules](bip005_modules.md) | 2026-11-11 | — | File modules with `export` and `import`. Destructuring (`BIP005-D3`) and a search path (`BIP005-D5`) are in the backlog. |
| **BIP006** | [Module sources and ahead-of-time compilation](bip006_module-sources-and-aot.md) | 2026-11-14 | — | `ModuleSource`s and `babblec`, whose reproducible jars run on a plain JRE. A Maven plugin, incremental builds and GraalVM native images are in the backlog. |
| **BIP007** | [Function effects and algebraic properties](bip007_effects.md) | 2026-11-14 | `RM002`, `RM007` | Inferred and checked effects (`pure`, `nothrow`, …) and algebraic properties (`idempotent`, `associative`, …), `axiom` contracts, `unique`/`frozen` ownership, `@TERMINATING`, and axiom fuzzing. `threadsafe` (§10) awaits `RM017`. |
| **BIP008** | [Removing dynamic typing](bip008_static-typing.md) | 2026-11-16 | — | Mandatory static typing: `any`, `T?`, unions, narrowing, generics and call-site inference. Indexing syntax (§5.1) is in the backlog. |
| **BIP009** | [Systematic interpreter and compiler test coverage](bip009_test-coverage.md) | 2026-11-17 | — | Differential specifications run in every mode, behind a JaCoCo coverage gate (`-Pbatest`). `BIP029` redesigned the format. |
| **BIP010** | [Simplify and refactor the type checker](bip010_type-checker-simplification.md) | 2026-11-18 | `RM004` | Split `TypeChecker` into focused collaborators (`TypeAlgebra`, `CallSolver`, `SlotInference`, …), from 6,828 to 2,154 lines, with no change in behavior. |
| **BIP011** | [Babble core types](bip011_core-types.md) | 2026-11-18 | `RM005` | Nine core scalars, five `java.util` collections plus `entry`, Java nullability alignment, and invariant mutable generics with `borrow` covariance. |
| **BIP012** | [Babble grammar improvements](bip012_grammar-improvements.md) | 2026-11-19 | `RM006` | A predicate-free LL(1)/LL(2) grammar (`fn`, `of` generics, `record`) parsed in pure `SLL`. |
| **BIP013** | [Iterator support and `for` loops](bip013_iterators.md) | 2026-11-19 | `RM009` | `for x in xs then (...)` over arrays, `Iterable`s, `Iterator`s and Babble iterables, with `break [expr]` and `continue`. |
| **BIP014** | [Compiler optimization passes](bip014_optimization-passes.md) | 2026-11-19 | `RM010`, `RM012`, `RM013`, `RM015` | Typed `HIR` and `-O1` Nanopass optimizer (`RM010`), e-graph core (`RM012`), `record` SROA/FBIP (`RM013`), unified structured `HIR` `-O2` (`BIP039`), and `O12` E-graph pipeline & algebraic loop rewrites (`RM015` / [BIP042](bip042_egraph-pipeline-rewrites.md)). |
| **BIP016** | [Consolidating effect annotations](bip016_consolidating-effect-annotations.md) | 2026-11-19 | `RM008` | Pure-by-default effects with a small opt-out vocabulary (`io`, `volatile`, `mut`, `shared`, `unique`), and return-through-borrow. |
| **BIP017** | [Higher-order function effects (`fn calling f`)](bip017_higher-order-function-effects.md) | 2026-11-19 | `RM009` | `fn calling f` forwards a callback's effects through higher-order functions, across modules, interfaces and function values. |
| **BIP019** | [Refactoring Babble axioms](bip019_refactoring-axioms.md) | 2026-11-20 | — | Every built-in assumption moved into `src/main/java/org/babblelang/axioms/`, with structured `axiom` syntax and a bytecode effect analyzer on by default. |
| **BIP020** | [Array types](bip020_array-types.md) | 2026-11-21 | — | `array of T` over plain JVM arrays, and compiled classes that extend `java.lang.Object`. |
| **BIP021** | [Optional, variable, generic and overloaded arguments](bip021_optional-variadic-overloaded-arguments.md) | 2026-11-21 | — | Optional, named and keyword-only arguments, Java varargs, generic functions, `xs: T...` and `...e` spread, and closed `overload` sets. |
| **BIP022** | [Intersection types](bip022_intersection-types.md) | 2026-11-21 | `RM011` | `A & B` over interfaces, with narrowing, overload meets and Java multi-bound type variables. |
| **BIP023** | [Type aliases](bip023_type-aliases.md) | 2026-11-21 | — | Transparent, generic `def Name = type T` aliases. |
| **BIP024** | [Self tail calls](bip024_tail-calls.md) | 2026-11-22 | — | Self tail calls in constant stack space, and `forever` to acknowledge code that never ends. |
| **BIP025** | [Compiling Babble to WebAssembly](bip025_compile-to-wasm.md) | 2026-11-22 | `RM018` | Whole-program compilation to WebAssembly 3.0 (WasmGC) for Node.js and browsers, passing every portable `.batest.md` case and rendering Argon byte for byte. |
| **BIP027** | [Tackling complexity in the compiler](bip027_tackling-complexity-in-the-compiler.md) | 2026-11-22 | `RM012` | Broke up the compiler's monoliths under 2,000-line ceilings and rebuilt effect, algebraic and termination analysis on a shared e-graph. |
| **BIP028** | [Exception handling (`try`, `catch`, `finally`)](bip028_exception-handling.md) | 2026-11-23 | — | Expression-oriented `try`/`catch`/`finally`/`throw`, a core `exception` type, and direct JVM exception propagation. |
| **BIP029** | [`.batest.md` v2 format and unified HIR/MIR golden testing](bip029_batest-v2-and-ir-goldens.md) | 2026-11-23 | — | The Markdown-based test format, with canonical `HIR`, `MIR` and `wat` golden assertions, `babble equivalent` blocks that compare a case's optimized `HIR` with a hand-written Babble program, and backend-scoped outcome blocks (`backend:jvm` / `backend:wasm`) for known JVM / WebAssembly divergences. |
| **BIP030** | [Axiom nullability and inferred effects](bip030_axiom-nullability-and-inferred-effects.md) | 2026-11-23 | — | `class notnull` and `T!` in axioms, so curated nullness no longer hides inferred effects. |
| **BIP031** | [First-class ranges (`range`), modulo (`mod`) and integer division (`//`)](bip031_ranges.md) | 2026-11-24 | `RM019` | Covariant `range of T` (`lo..hi`, `lo..<hi`), stepped/reversed progressions, floored `mod` and `//`/`//=`, `@TERMINATING` certification, allocation-free counted `for` loops, E-graph laws, and `-O1`/`-O2`/Wasm 3.0 lowering. |
| **BIP034** | [Immutable `def` and mutable `var` bindings](bip034_immutable-def-and-mutable-var.md) | 2026-11-25 | — | Non-reassignable `def` and explicit `var`, which make top-level reads pure, let closures capture by value, and allow `ACC_FINAL` fields. |
| **BIP037** | [Babble test hygiene](bip037_babble-test-hygiene.md) | 2026-11-26 | — | Consolidates testing guidelines into `src/test/AGENTS.md`, retires `src/test/babble/` and `ScriptTestCase` in favor of `.batest.md`, consolidates `org.babblelang.compiler` tests into 2 JVM-internal classes with behavioral/IR coverage in `src/test/batest/`, and extends `FormatterTestCase` to `.batest.md`. |
| **BIP038** | [Pattern matching (`match`)](bip038_pattern-matching.md) | 2026-11-25 | `RM024` | Expression-oriented `match x case <pattern> [if <guard>] then (...) else (...)` with explicit `def` bindings, value/relational/range/`in` patterns and `x in c` / `x not in c` operators, Babble & Java `record` and `list`/`array` destructuring, Maranget compile-time exhaustiveness & reachability, effect/ownership/`SCP` integration, JVM jump tables, `-O1` folding/SROA, `-O2` SCCP folding, and Wasm `br_table`. |
| **BIP039** | [MIR deorbitation](bip039_mir-deorbitation.md) | 2026-11-26 | — | Unified `HIR` and `MIR` into a single enriched structured `HIR` (`IrEffect`/`AliasClass`, `Narrow`, `Convert`/`Widen`, `HirLiveness`, `HirPredicateReorder`, full `HirLicm`/`HirDce`, `HirSccp`, dominator-scoped `HirAeGraph`, `HirSlotAllocator`, statement-position `valueNeeded`), unlocked `-O2` for WebAssembly 3.0, and retired all 29 legacy MIR files + `IrTier.MIR`. |
| **BIP040** | [Constructors (`init`)](bip040_constructors.md) | 2026-11-27 | — | Dedicated `init` constructor clauses (`[private] init [effects] [(params) ->] ( body )`), declarative `class`/`record`/`object` bodies, uninitialized `def`/`var` fields, closed `BIP021` constructor overloading, `this(...)` delegation with pre-delegation locals, static `FieldInitAnalysis` definite/single-assignment checking, pure-by-default `BIP016`/`BIP017` constructor effects, direct JVM `<init>` with `ACC_FINAL` on all `def` fields, and WasmGC local-staged immutable `(field T)` lowering (`BIP040-I1`–`I5`). |
| **BIP041** | [`-crib`: fast isolated HTTP `.batest.md` runner](bip041_crib-server.md) | 2026-11-27 | — | Loopback HTTP server (`Main -crib`, `POST /crib?<options>`, `GET /health`, `POST /recycle`, zero new Maven deps via `jdk.httpserver`) running `.batest.md` payloads across `interpret`, `-O0`, `-O1`, unified `HIR` `-O2`, and optional `wasm-O1`/`wasm-O2` inside a warm, poison-audited, killable worker JVM pool (~10–50 ms/trial) with automatic cross-mode parity diffing, per-engine `BabbleCompiler.resolveVerify`, `ClassValue` cache fixes, and JUnit-free `org.babblelang.batest` extraction. `BIP041-I5` JDWP-based fast coverage probes (`probe=Class:line`, per-case, per-mode reached and gate-credited answers in milliseconds instead of a JaCoCo run); planned: `BIP041-P6` exact branch credit from suite baselines. |
| **BIP042** | [E-Graph pipeline & algebraic loop rewrites](bip042_egraph-pipeline-rewrites.md) | 2026-11-27 | `RM015` | Completed `BIP014-I5` Half B (`O12`) independently of a standard library via Lift → Saturate → Extract → Lower over `org.babblelang.ir.egraph` (`injective`/`monotone` `AlgebraicRules`, cross-statement `HirAeGraphPass` cancellation, 11-op `PIPE_*` E-node dialect, monotonic selectivity-weighted `EGraph.CostModel`, declarative `PipelineRules` `R1`–`R8`, and `PipelineRewritePass` at `-O2` for JVM and WebAssembly 3.0) with a clean lifting seam for future `std/` combinators (`BIP042-I1`–`I4`). |

### In progress

| BIP | Title | Date | Status | Summary |
|---|---|---|---|---|
| **BIP015** | [Down with the ants](bip015_down-with-the-ants.md) | 2026-11-19 | Draft (`BIP015-Q1`–`Q8` open) | Whether to keep ANTLR4, put a Babble-owned AST behind it, or replace it, for example with a hand-written parser. Decided first in `RM014`. |
| **BIP018** | [Tracking Java improvements](bip018_tracking-java-improvements.md) | 2026-11-20 | Decided (`BIP018-P0`–`P4` planned) | Babble editions that track JDK LTS releases, a multi-module split, a Class-File API backend and `babblec -target N`. Unblocked now that `BIP014` is complete (`RM025`, `RM016`, `RM017`). |
| **BIP026** | [Multiline strings and string templates](bip026_multiline-strings-and-string-templates.md) | 2026-11-22 | Partially implemented | Multiline and raw strings landed (`BIP026-I1`). String templates (`t"..."`, lazy placeholders, evaluation policies) are open (`BIP026-Q4`–`Q10` → `BIP026-P2`–`P5`, `RM014`). |
| **BIP032** | [The Great Escape — adversarial search for inconsistencies in Babble types and effects](bip032_the-great-escape.md) | 2026-11-24 | Decided (`BIP032-P1`–`P4` planned) | Red-team probes, white-box property tests, runtime canary oracles and a delta-minimizing soundness fuzzer across types, effects, ownership, optimizer/Wasm parity, axioms and verifiers (`RM021`). |
| **BIP033** | [Tensors as core types with dimensional safety](bip033_tensors.md) | 2026-11-25 | Decided (`BIP033-P1`–`P6` planned) | Core `float16`/`bfloat16` scalars and immutable `tensor of (DType, ...)` types with static/symbolic/dynamic/labeled shapes, E-graph algebraic dim solving, scalar + labeled-subset broadcasting, `matmul`/`einsum`, `unique` FBIP reuse, and a `java.base` strided runtime behind `TensorBackend` SPI (with a compiled-region hook for optional StableHLO/XLA PJRT backends) (`RM023`). |
| **BIP035** | [`babblebabble`: a Babble interpreter written in Babble](bip035_babblebabble.md) | 2026-11-25 | Draft (`BIP035-Q1`–`Q11` open; `BIP035-P1`–`P6` planned) | First-class pure-Babble interpreter in `src/main/babble/babblebabble/` (zero `java.*` core, hand-written lexer/Pratt parser/evaluator, `Mode.BABBLEBABBLE`) integrated with `DifferentialTestCase` and `BatestTestCase`, targeting byte-identical Argon, meta-circular "`babblebabblebabble`", and `BIP025` Wasm playground compilation (`RM022`). |
| **BIP036** | [Compiler simplification, front-end data model and god-class splits](bip036_compiler-simplification-and-god-class-splits.md) | 2026-11-25 | Decided (`BIP036-P1`, `P6`–`P9` remaining; `P2`/`P4` retired by `BIP039`; `P3`/`P5` splits landed) | A lifetime-separated front-end data model (`FileFacts`, single-source `SlotInference`, fresh-per-walk `TypingPass`, `DiagnosticSink`) that retires `TypeChecker.resetPass()`, pure splits of the remaining oversized classes (`EffectBodyWalker`, `CallEffectAnalyzer`, `EffectAstExtractors`, `CallEmitter`, `WasmCoreEmitter`, `WasmCallEmitter`, `WasmObjectSystem`, `AxiomData`), a repository-wide 1,500-line ceiling, and clean seams ahead of `BIP015` Option 2 (`RM020`). |
| **BIP043** | [Verified structured parallelism (`Send`, `Sync`, `threadsafe`, `parallel`, `std/parallel`)](bip043_parallelism.md) | 2026-11-28 | Draft (`BIP043-D1`–`D9` settled; `BIP043-Q1`–`Q6` open; `BIP043-P1`–`P6` planned) | Structured data & task parallelism with auto-derived erased `Send`/`Sync` marker interfaces, pure-by-default `threadsafe` effect inference, scoped `unique` borrowing & disjoint in-place parallel mutation, minimal `parallel (def ...) [then (...)]` fork-join, `std/parallel` combinators, thread-safe `Interpreter`, adaptive `PlatformRuntime` chunking, and portable sequential Wasm 3.0 lowering (`RM017`). |
| **BIP046** | [Formal verification strategies for Babble](bip046_formal-verification-strategies.md) | 2026-11-28 | Draft (`BIP046-Q1`–`Q6` open; `BIP046-P1`–`P4` tentative) | Survey and strategic blueprint for formally verifying Babble across its pipeline (prioritizing `BIP044` static hierarchies, draft `BIP043` parallelism, and E-graph/algebraic rewrite rules): TCB analysis, 6 verification strategies, neutral 2026 SOTA tooling survey weighted for CS/compiler domain fit with tutorial links, agentic proof engineering, a 6-language `Purity` Rosetta proof, 10 verified compiler case studies, distilled lessons learned, and 3 comparative rollout strategies. |
| **BIP047** | [Scalar bounds (two-layer interval-with-holes analysis & bounded scalar types)](bip047_scalar-bounds.md) | 2026-11-28 | Partially implemented (Layer 1 `BIP047-I1`–`I5` implemented; Layer 2 `BIP047-P6`–`P7` planned; `BIP047-D1`–`D20` settled) | Two-layer scalar bounds over one wraparound-sound `IntBounds` domain (`[min, max] \ holes` in `BIP047-I1`–`I4`, generalized to canonical disjoint closed intervals ≤ 16 in `BIP047-I5` to unify multiple positive/negative ranges, exact discrete sets `{1, 42, 1337}`, wide excluded ranges, and partial wraparound): Layer 1 (`BIP047-I1`–`I5`) compiler-inferred `-O2` CVRP, `BIP031` range-literal bound derivation (separating element vs. endpoint bounds), `NarrowKind.BOUNDS` guard anchoring, symbolic `0 <= i < arr.size()` WebAssembly 3.0 BCE, `nothrow`-gated LICM/DCE/CSE, inline `div_u`/`rem_u`/`IDIV`/`IREM`, axiom-only `nonneg`/`positive`/`nonzero` modifiers, and `TypedModuleSummary` return bounds; optional Layer 2 (`BIP047-P6`–`P7`) pure-`SLL` bounded scalar types (`int(> 0, != 5)`, `int(0..<100)`), derived `range of T` typing, `BIP038` `match` exhaustiveness, and `BIP019` axioms. |
| **BIP048** | [`literally` optimization guard](bip048_literally-optimization-guard.md) | 2026-11-29 | Decided (`BIP048-D1`–`D10` settled; `BIP048-P1`–`P4` planned) | Expression-level `literally ( ... )` optimization barrier (`LITERALLY NL* block`, pure `SLL`, aligning `forever` to `FOREVER NL* block`) that preserves its body at exact `-O0` HIR under `-O1`/`-O2`, acts as an opaque, DCE/CSE/LICM-immune value boundary to surrounding code with a strict outer-constant wall, remains transparent to `BIP008` types and `BIP016` effects, prints as `(literally ...)` in canonical HIR goldens, and lowers with zero runtime overhead to `Interpreter`, JVM bytecode, and WebAssembly 3.0. |

### Reference / Informational

| BIP | Title | Date | Status | Summary |
|---|---|---|---|---|
| **BIP044** | [Babble hierarchies — data types, reference capabilities, and function effects](bip044_babble-hierarchies.md) | 2026-11-28 | Active (Reference) | Authoritative conceptual map and terminology guide unifying Babble's three static hierarchies (Data Types, Reference Capabilities, Function Effects), Layer 1 internals vs. Layer 2 syntax, variance, `ModalKindTable` mode crossing, cross-hierarchy bridges, conceptual seams, and how draft `BIP043` extends all three without adding a fourth. |
| **BIP045** | [The Optimization Zoo](bip045_the-optimization-zoo.md) | 2026-11-28 | Active (Reference; `BIP045-I1` implemented) | Complete Babble-level field guide to all 49 currently implemented optimizations across the HIR Nanopass optimizer (`-O1`, `-O2`), E-graph algebraic & pipeline rewrites, `record` SROA & FBIP reuse, lowering, JVM & WebAssembly 3.0 backends, and `babblec` AOT tree-shaking, each illustrated with a tiny equivalent Before/After Babble pair and its soundness boundary. |

## Milestones done

Each milestone was verified in every execution mode of its time, with a byte-identical render of `examples/raytracer-argon/scene.ppm`.

#### RM001 — Typed primitive lowering & static dispatch

Static types drive unboxed locals, fields and closure cells, `$spec` entry points and direct Java dispatch: Argon rendered in 46.1 s instead of 59.3 s. Notes in [BIP001 §19](bip001_bytecode-compiler.md#19-design--implementation-notes-rm001--typed-primitive-lowering-and-static-dispatch).

- Spans: `BIP001`, `BIP002`, `BIP003`, `BIP004`, `BIP005`, `BIP008`

#### RM002 — Core effect & `axiom` contract layer

Effect and algebraic-property inference and checking (`BIP007-I1`, `BIP007-D1`–`D4`), entirely in the front end.

- Spans: `BIP007`, `BIP002`, `BIP004`, `BIP005`, `BIP006`, `BIP008`

#### RM003 — JVM interfaces & proxy-free adapters

Babble interfaces compile to real JVM interfaces, compiled classes implement Java interfaces directly, and cached `LambdaMetafactory` adapters replace `Proxy`. Notes in [BIP001 §20](bip001_bytecode-compiler.md#20-design--implementation-notes-rm003--jvm-interfaces-java-interface-bridges-and-lambdametafactory-sam-adapters).

- Spans: `BIP001`, `BIP002`, `BIP006`

#### RM004 — Type-checker simplification & modular architecture

`TypeChecker` split into focused collaborators with no change in behavior (`BIP010-I1`–`I6`). Notes in [BIP010 §7](bip010_type-checker-simplification.md#7-implementation-notes-rm004).

- Spans: `BIP010`, `BIP001`, `BIP004`, `BIP005`, `BIP007`, `BIP008`, `BIP009`

#### RM005 — Core scalar & collection types, Java nullability

The core type roster, Java nullability alignment and unboxing of all eight JVM primitives (`BIP011-I1`–`I6`).

- Spans: `BIP011`, `BIP001`, `BIP002`, `BIP007`, `BIP008`, `BIP009`, `BIP010`

#### RM006 — Predicate-free grammar

Removed all 10 semantic predicates and the custom lookahead code from `Babble.g4`, for pure `SLL` parsing (`BIP012-I1`–`I4`).

- Spans: `BIP012`, `BIP002`, `BIP007`, `BIP008`, `BIP009`, `BIP011`

#### RM007 — Ownership, `frozen` types & axiom verification

`unique` and `frozen`, `move`/`freeze`/`discard`, `@TERMINATING`, errors for unused pure expressions, the bytecode effect analyzer and axiom fuzzing (`BIP007-I2`–`I3`).

- Spans: `BIP007`, `BIP006`, `BIP008`, `BIP010`, `BIP011`, `BIP012`

#### RM008 — Pure-by-default effects & return-through-borrow

The pure-by-default effect syntax (`BIP016-I1`–`I4`), which took Argon from 439 effect keywords to 28.

- Spans: `BIP016`, `BIP006`, `BIP007`, `BIP009`, `BIP010`, `BIP011`, `BIP012`

#### RM009 — Iterators, loop control & higher-order function effects

`for` loops, `break [expr]` and `continue` (`BIP013-I1`–`I4`), and `fn calling f` (`BIP017-I1`–`I3`).

- Spans: `BIP013`, `BIP017`, `BIP010`, `BIP011`, `BIP012`, `BIP016`

#### RM010 — Typed `HIR` compiler & Nanopass optimizer

Replaced `CodeGenerator` with a typed `HIR` and `HirEmitter`, and made `-O1` the default (`BIP014-I0`–`I2`): 3.8× faster on small helper calls, 2.1× on loop-invariant pure calls.

- Spans: `BIP014`, `BIP001`, `BIP006`, `BIP007`, `BIP009`, `BIP010`, `BIP011`, `BIP013`, `BIP016`, `BIP017`

#### RM011 — Intersection types & multiline strings

Completed intersection types (`BIP022-I2`) and added multiline and raw strings (`BIP026-I1`).

- Spans: `BIP022`, `BIP026`, `BIP012`, `BIP021`

#### RM012 — Compiler modularity & algorithmic modernization

Broke up `CallSolver`, `HirEmitter` and `EffectChecker`, added the shared e-graph (Half A of `BIP014-I5`), and modernized effect, algebraic and termination analysis (`BIP027-I1`–`I6`).

- Spans: `BIP027`, `BIP014`, `BIP007`, `BIP009`, `BIP016`, `BIP017`, `BIP019`

#### RM013 — `record`-centric optimizations & SSA `MIR`

Scalar replacement and reuse of `record`s at `-O1` (`BIP014-I4`), and the per-function SSA `MIR` tier at `-O2` (`BIP014-I3`): a `record` dot-product loop runs 1.8× faster than at `-O1`.

- Spans: `BIP014`, `BIP002`, `BIP007`, `BIP011`, `BIP016`, `BIP024`, `BIP028`, `BIP029`

#### RM018 — WebAssembly 3.0 backend

Whole-program compilation from `HIR` to WebAssembly 3.0 (`BIP025-I0`–`I5`), with every portable `.batest.md` case passing on Node.js and Argon rendered byte for byte.

- Spans: `BIP025`, `BIP009`, `BIP014`, `BIP019`, `BIP020`, `BIP022`, `BIP024`, `BIP028`, `BIP029`, `BIP030`, `BIP034`

#### RM019 — Ranges (`range`, `mod`, `//`)

First-class immutable covariant `range of T` (`lo..hi`, `lo..<hi`), stepped and reversed discrete progressions, floored `mod` and `//`/`//=`, sealed-interface + Java `record` `Range` runtime & axioms, `@TERMINATING` certification, allocation-free counted `for` loops, E-graph algebraic laws, `.contains()` deforestation, power-of-two / non-negative strength reduction, and `-O1`/`-O2`/Wasm 3.0 lowering (`BIP031-I1`–`I3`).

- Spans: `BIP031`, `BIP012`, `BIP013`, `BIP014`, `BIP016`, `BIP019`, `BIP025`, `BIP027`, `BIP029`, `BIP034`

#### RM024 — Pattern matching (`match`)

Expression-oriented `match x case <pattern> [if <guard>] then (...) else (...)` (`BIP038-I1`–`I6`), with the `x in c` / `x not in c` membership operators, across `Babble.g4` (pure `SLL`), `Formatter`, `BabbleSession.classify`, `MatchTyper` + ANTLR-free Maranget `MatchExhaustiveness` (`bool`, `T?`, unions, Java `enum`/`sealed`, nested records, `list`/`array` lengths, counterexample witnesses, reachability, redundant `else` warning), `EffectBodyWalker` (`@BORROWED`/`@UNIQUE`/`frozen`/`nothrow`) & `SizeChangeTermination` structural descent through record destructuring, `Interpreter`, `HirExpr.Match` / `HirPattern`, JVM `MatchEmitter` (`TABLESWITCH`/`LOOKUPSWITCH`/string hash-switch/AOT enum switch-map), `-O1` constant folding & `ScalarReplacePass` SROA on `match RecordNew(...)`, `-O2` `MirTerminator.Switch` + `SccpPass` constant `Switch` folding, and WebAssembly 3.0 `WasmMatchEmitter` (`br_table`, `ref.test`, `struct.get`).

- Spans: `BIP038`, `BIP002`, `BIP008`, `BIP012`, `BIP013`, `BIP014`, `BIP016`, `BIP019`, `BIP024`, `BIP025`, `BIP027`, `BIP029`, `BIP031`, `BIP034`, `BIP037`

#### RM015 — E-graph pipeline & algebraic loop rewrites (`BIP042`)

Completed `BIP014-I5` Half B (`O12`) independently of a standard library via [BIP042](bip042_egraph-pipeline-rewrites.md) (`BIP042-I1`–`I4`): shared `EGraph` `injective`/`monotone` algebraic comparison rules (`-O1`/`-O2` + `AlgebraicVerifier`), dominator-scoped cross-statement `UnaryCallOrigin` cancellation in `HirAeGraphPass`, Java `axiom` algebraic trait propagation in `EffectChecker.recordAllCallEffects`, the 11-op `PIPE_*` E-node dialect, monotonic selectivity-weighted `PipelineRules.costModel()`, declarative `PipelineRules` (`R1`–`R8`), and `PipelineRewritePass` (`HirPipelineLifter`, `HirPipelineAnalysis`, `HirPipelineLowerer`) at `-O2` across both JVM bytecode and WebAssembly 3.0 (6.0× faster than `-O1` and 11.4× faster than `-O0` on the fused `pipeline` benchmark, zero intermediate `ArrayList` allocations), unlocking `BIP018-P1` (`RM016`).

- Spans: `BIP042`, `BIP014`, `BIP007`, `BIP011`, `BIP013`, `BIP016`, `BIP017`, `BIP025`, `BIP027`, `BIP029`, `BIP031`, `BIP034`, `BIP039`

## Roadmap

The milestones below sequence what remains: `BIP015-Q1`–`Q8`, `BIP018-P0`–`P4`, `BIP026-P2`–`P5`, `BIP032-P1`–`P4`, `BIP033-P1`–`P6`, `BIP035-Q1`–`Q11` / `BIP035-P1`–`P6`, `BIP036-P1`, `P6`–`P9`, and `BIP043-Q1`–`Q6` / `BIP043-P1`–`P6`. Work that no BIP specifies yet is in the [backlog](#backlog-awaiting-a-bip); a milestone that needs one of those items starts by writing its BIP.

Every milestone ends with `mvn -B package -PO2` green in all execution modes (`interpret`, `-O0`, `-O1`, `-O2`, `wasm-js -O1`/`-O2`), `ParserGrammarTestCase`, `RuntimeBoundaryTestCase`, `ArchitectureBoundaryTestCase`, `AxiomsTestCase`, `-format -check`, the `-Pbatest` coverage gate, and a byte-identical render of `examples/raytracer/assets/scene.ppm`. The exit criteria below list only what each milestone adds.

The order follows constraints recorded in the BIPs:

- **Simplify before large front-end work.** `BIP036` (`RM020`) retires `TypeChecker`'s mutable blackboard and splits every god class under 1,500 lines, giving `BIP015` Option 2 and large front-end additions (`BIP033`) clean seams.
- **Harden soundness early.** `BIP032` (`RM021`) can run now, catching type, effect, ownership, optimizer and Wasm escapes before `RM017` parallelism relies on stronger static guarantees.
- **Safety nets at any time.** The JDK 25 and 27 CI legs (`BIP018-P0`, `RM025`, exempt from `BIP018-D4`) and a thread-safe `Interpreter` depend on nothing.
- **`BIP014` is complete (`RM015`), unblocking `BIP018-P1` (`RM016`).** [BIP042](bip042_egraph-pipeline-rewrites.md) completed `BIP014-I5` Half B (`O12`) independently of a standard library, leaving `std/...` (`BIP005-D5`) cleanly decoupled in the backlog to plug into `BIP042`'s `HirPipelineLifter` seam when proposed.
- **Choose the parser before string templates.** `BIP026-P2` splits `Babble.g4` into lexer modes, so `BIP015` is settled first (`RM014`). Neither is on the critical path to `BIP018`.
- **Tensors and `babblebabble` are independent.** `BIP033` (`RM023`) is a predicate-free grammar addition independent of `BIP015` and `BIP018` (plugging into `BIP018` SIMD/FFM and optional StableHLO/XLA PJRT region backends later via its `TensorBackend` SPI); `BIP035` (`RM022`) builds on the landed `BIP025` Wasm backend and `BIP034` bindings as an independent differential oracle and symbolic benchmark.

| Milestone | Slice | Remaining BIP work | Prerequisites | Notes |
|---|---|---|---|---|
| **RM014** | Front-end decision & string templates | `BIP015-Q1`–`Q8` (and the migration it picks); `BIP026-Q4`–`Q10` → `BIP026-P2`–`P5` | `RM012` (`RM020` recommended ahead of `BIP015` Option 2) | A parser migration, if chosen, lands before `BIP026-P2`. |
| **RM016** | `Babble 21` & `Babble 25` editions | `BIP018-P1`–`P2` | `RM025` (`RM015` landed) | Unblocked by `RM015` (`BIP014` complete, `BIP018-D4`). |
| **RM017** | Verified parallelism, `Babble 28` & Valhalla | `BIP018-P3`–`P4`, `BIP043-Q1`–`Q6` → `BIP043-P1`–`P6` (`BIP007` §10) | `RM016`; `std/...` | `BIP043-P1` (thread-safe `Interpreter`) can land any time before. |
| **RM020** | Compiler simplification & god-class splits | `BIP036-P1`, `P6`–`P9` (`P2`/`P4` retired by `BIP039`; `P3`/`P5` splits landed) | `RM013`, `RM018` | Can run now; shrinks the blast radius of `RM014` (`BIP015` Option 2) and `RM023`. |
| **RM021** | Adversarial soundness (*The Great Escape*) | `BIP032-P1`–`P4` | `RM013`, `RM018` | Actively underway (accelerated by landed `BIP041` `-crib`); hardens soundness ahead of `RM017`. |
| **RM022** | `babblebabble` pure-Babble interpreter | `BIP035-Q1`–`Q11` → `BIP035-P1`–`P6` | `RM018` | Draft; independent of `BIP015` and `BIP018`, can run alongside the others. |
| **RM023** | Tensors with dimensional safety | `BIP033-P1`–`P6` | `RM013`, `RM018` | Independent of `BIP015` and `BIP018` (`RM020` recommended ahead of large front-end additions). |
| **RM025** | JDK 25 & 27 CI legs | `BIP018-P0` | — | Any time (exempt from `BIP018-D4`). |

### RM014 — Front-end decision & string templates

Settle [BIP015](bip015_down-with-the-ants.md) before the lexer-mode split, then build string templates on the chosen front end.

- **Spans:** `BIP015`, `BIP026`, `BIP012`, `BIP014`, `BIP016`, `BIP017`, `BIP019`, `BIP029`
- **Decision first:** settle `BIP015-Q1`–`Q8`: keep ANTLR4, put a Babble-owned AST behind it (building on `RM020`'s `BIP036` seams), or replace it. A migration, if chosen, lands first, with identical parses and `BabbleSession.classify` results on every source (`RM019`'s ranges and `RM024`'s `match` included, if landed), so `BIP026-P2` is written once.
- **Deliverables:**
  - `BIP026-P2`: template syntax (`t"..."`, `t"""..."""`, `rt"..."`, `t$$"""..."""`, `$(expr)`) through lexer modes, with formatter and `classify` support.
  - `BIP026-P3`–`P4`: `java.base`-only `Template` and `Placeholder` with lazy memoization, `template`/`placeholder` core types, evaluation policies (`tmpl.eval(policy)`) and effect tracking.
  - `BIP026-P5`: constant folding and `StringConcatFactory` lowering of direct `.render()` calls at `-O1`.
- **Exit criteria:** template specifications and effect tests, no `Template` allocation on a direct `.render()`, and the coverage gate extended to the parser if ANTLR4 goes (`BIP015-Q8`).

### RM016 — `Babble 21` & `Babble 25` editions

Continue [BIP018](bip018_tracking-java-improvements.md) now that `BIP014` is complete: the module split, and a `Babble 25` edition without ASM.

- **Spans:** `BIP018`, `BIP006`, `BIP014`, `BIP019`, `BIP034`
- **Depends on:** `RM025` (the CI legs); `RM015` (`BIP014` complete, `BIP018-D4`) has landed.
- **Deliverables:**
  - `BIP018-P1`: the `babble-runtime` / `babble-core` / `babble-backend-asm` / `babble-21` split behind SPIs, with no change in behavior, and `babblec -target N`.
  - `BIP018-P2`: a Class-File API backend, `ScopedValue`, `lazy def`, `scoped def`, target-gated `std/foreign`, and JEP 500 trusted-final `ACC_FINAL` on immutable fields (building on `BIP034-I5`).
- **Exit criteria:** identical results across `interpret`, `babble-21`, `babble-25` and `babble-25 -target 21`, and a boundary test per module.

### RM017 — Verified parallelism, `Babble 28` & Valhalla

Deliver [BIP043](bip043_parallelism.md) (making Babble safe on several threads in both backends with verified `Send`/`Sync`/`threadsafe` checks, `parallel (...)` fork-join, and `std/parallel` combinators), and back it with structured concurrency and value classes on newer JDKs.

- **Spans:** `BIP043`, `BIP007`, `BIP018`, `BIP002`, `BIP011`, `BIP016`, `BIP017`, `BIP020`, `BIP021`, `BIP022`, `BIP025`, `BIP042`
- **Depends on:** `RM016` and `std/...` (`BIP005-D5`). `BIP043-P1` (thread-safe `Interpreter`) is independent.
- **Deliverables:**
  - `BIP043-P1`: A thread-safe `Interpreter` (no mutable current-scope field, audited runtime caches), so multi-threaded `examples/raytracer/raytracer_jvm.ba` renders run interpreted.
  - `BIP043-P2`–`P6`: Settle `BIP043-Q1`–`Q6` and deliver auto-derived `Send`/`Sync` marker interfaces, pure-by-default `threadsafe` inference, scoped `unique` borrowing & disjoint in-place parallel mutation, `parallel (def ... ) [then (...)]`, portable `std/parallel` combinators (`map`, `filter`, `reduce`, `forEach`, `fill`, `mapInPlace`, `forEachMut`), and `examples/raytracer` migration.
  - `BIP018-P3`: `StructuredTaskScope`-backed combinators and `babble-28`.
  - `BIP018-P4`: `babble-28-preview` with `record`s as value classes (JEP 401).
- **Exit criteria:** multi-threaded differential tests, race-freedom checks on `parallel (...)` and the combinators, Wasm 3.0 sequential portability parity, and Argon allocation and throughput benchmarks on each edition.

### RM020 — Compiler simplification & god-class splits

Deliver [BIP036](bip036_compiler-simplification-and-god-class-splits.md) with zero behavioral change, dismantling every remaining compiler god class and tightening the repository-wide file ceiling to 1,500 lines ahead of `BIP015` Option 2.

- **Spans:** `BIP036`, `BIP010`, `BIP014`, `BIP015`, `BIP019`, `BIP025`, `BIP027`, `BIP039`
- **Depends on:** `RM013`, `RM018`.
- **Deliverables:**
  - `BIP036-P1`: lifetime-separated `TypeChecker` data model (`FileFacts`, single-source `SlotInference`, fresh-per-walk `TypingPass`, `DiagnosticSink`) retiring `TypeChecker.resetPass()` (collaborators `ExpressionTyper`, `ExceptionTyper`, `CallableTyper`, `TypeCheckDiagnostics` already landed).
  - `BIP036-P6`–`P7`: pure structural splits of `EffectBodyWalker`/`CallEffectAnalyzer`/`EffectAstExtractors` and `CallEmitter` (`BIP036-P2`/`P4` retired when `BIP039` deorbited MIR; `BIP036-P3` `HirBuilder`, `BIP036-P5` `LoweringAnalyzer`/`DispatchTargetDeriver`, and `HirEmitter` splits already landed).
  - `BIP036-P8`–`P9`: remaining Wasm backend splits (`WasmCoreEmitter`, `WasmCallEmitter`, `WasmObjectSystem`; `WasmFuncEmitter` and `WasmRuntimeGen` splits already landed), `AxiomParser`/`AxiomData` AST isolation (`ScalarReplacePass` already split in `BIP039-I0`), and tightening `ArchitectureBoundaryTestCase` from `<= 2,000` (with 5 grandfathered exemptions) to a universal `<= 1,500`-line lock-in.
- **Exit criteria:** `ArchitectureBoundaryTestCase` enforcing `<= 1,500` LOC on every `.java` file in `src/main/java` and `AxiomData` in `ANTLR_FREE_ANALYSIS_CORES`, with zero semantic regressions.

### RM021 — Adversarial soundness (*The Great Escape*)

Deliver [BIP032](bip032_the-great-escape.md) and its fast isolated HTTP `.batest.md` runner [BIP041](bip041_crib-server.md) (`-crib`), turning ad-hoc bug hunting into a permanent adversarial defense layer across types, effects, ownership, optimizer/Wasm parity, Java axioms and algebraic/termination verifiers.

- **Spans:** `BIP032`, `BIP041`, `BIP007`, `BIP008`, `BIP014`, `BIP016`, `BIP017`, `BIP019`, `BIP025`, `BIP027`, `BIP028`, `BIP029`, `BIP030`, `BIP034`, `BIP039`
- **Depends on:** `RM013`, `RM018`. Independent of `RM014` and `RM020`; can run in parallel.
- **Deliverables:**
  - `BIP041-I1`–`I4`: `-crib` loopback HTTP `.batest.md` server (`POST /crib?<options>`, warm poison-audited killable worker JVM pool, JUnit-free `org.babblelang.batest` extraction, per-engine `BabbleCompiler.resolveVerify(engine)`, `ClassValue` cache-leak fixes, automatic multi-mode parity diffing, and optional isolated `wasm-O1`/`wasm-O2` execution) accelerating interactive adversarial trials from ~20 s to ~10–50 ms.
  - `BIP032-P1`: exclude quarantined `src/test/batest/jailbreaks/` from normal CI `batest` runners (`BatestTestCase`, `WasmBatestTestCase`, `FormatterTestCase`, `ParserGrammarTestCase`), run Wave 1 red-team probes interactively via `-crib` (`BIP041`, saving confirmed jailbreaks to `src/test/batest/jailbreaks/*.batest.md`), add package-private white-box property tests (`TypeAlgebra`, `EffectSet`, `Reachability.Origin`, axiom monotonicity), and run the separate remediation process (reproduce in `-crib` → fix → promote fixed tests to normal `src/test/batest/` suites such as `soundness/`).
  - `BIP032-P2`–`P3`: Tier 1 runtime canary oracles, parallel-safe Tier 2 multi-mode differential/verifier oracle (reusing `BIP041-I1`'s `BabbleCompiler.resolveVerify(engine)` and `org.babblelang.batest`), layered combinatorial-matrix + AST + corpus/EMI generators, parse-tree-guided `.batest.md`-emitting delta-minimizer, `<= 5s` `EscapeSmokeTestCase`, and opt-in `-Pescape` soak profile.
  - `BIP032-P4`: deep `-Pescape` soak campaigns across all 6 surfaces (including `BIP034` `def`/`var` and portable Wasm parity) and full remediation of confirmed escapes (`BIP032-D7`).
- **Exit criteria:** `EscapeSmokeTestCase` (`<= 5s` deterministic single-leg smoke in `mvn test`), `0` untriaged `S0`/`S1` escapes from `-Pescape` soak, and every confirmed escape locked in `src/test/batest/soundness/*.batest.md`.

### RM022 — `babblebabble` pure-Babble interpreter

Settle [BIP035](bip035_babblebabble.md) (`BIP035-Q1`–`Q11`) and build a first-class pure-Babble interpreter under `src/main/babble/babblebabble/` as a symbolic compiler stress test, independent differential oracle and browser Wasm playground.

- **Spans:** `BIP035`, `BIP012`, `BIP013`, `BIP015`, `BIP020`, `BIP021`, `BIP024`, `BIP025`, `BIP026`, `BIP028`, `BIP029`, `BIP031`, `BIP034`, `BIP038`, `BIP040`
- **Depends on:** `RM018` (`BIP025` Wasm portability & backend). Independent of `RM014` and `RM016`.
- **Deliverables:**
  - `BIP035-P1`–`P3`: zero-`java.*` hand-written lexer, JEP 378 string decoder, LL(1)/LL(2) recursive-descent + Pratt parser, pre-evaluation scope/tail-call pass, and evaluator covering Babble's full pure-Babble runtime semantics (`BIP002`–`BIP040`).
  - `BIP035-P4`–`P5`: modules, sessions, `BabbleScriptEngine.Mode.BABBLEBABBLE` host adapter (keeping `babble-runtime.jar` untouched), `DifferentialTestCase`/`BatestTestCase` integration, byte-identical Argon rendered by `babblebabble`, meta-circular "`babblebabblebabble`" self-hosting, and `babblec -target wasm-js` playground compilation.
  - `BIP035-P6` *(optional)*: self-hosted static type checker (`typechecker.ba`).
- **Exit criteria:** `BabbleBabblePortabilityTestCase` (0 `java.*` imports, `WasmPortabilityChecker` clean), 100% parse parity across all `.ba` and `.batest.md` sources, `0` divergences on portable specs, byte-identical Argon via `babblebabble`, and verified meta-circular & Wasm playground runs.

### RM023 — Tensors with dimensional safety

Deliver [BIP033](bip033_tensors.md), adding ML-first core `float16`/`bfloat16` scalars and immutable, dimensionally-safe `tensor of (DType, ...)` types across Babble's front end, `java.base`-only runtime, and unified `HIR`/JVM/Wasm backends.

- **Spans:** `BIP033`, `BIP011`, `BIP012`, `BIP013`, `BIP014`, `BIP016`, `BIP017`, `BIP019`, `BIP020`, `BIP021`, `BIP023`, `BIP025`, `BIP027`, `BIP028`, `BIP029`, `BIP034`, `BIP039`
- **Depends on:** `RM013`, `RM018` (`RM020` recommended ahead of large front-end additions). Independent of `BIP015` and `BIP018`.
- **Deliverables:**
  - `BIP033-P1`: full core `float16` & `bfloat16` scalars (`Float16`/`BFloat16 extends Number`, `PrimitiveKind.binaryPromote` DAG, unboxed `short` carrier with `Bootstrap.typedCallTagged` disambiguation, contextual & suffix literals, axioms).
  - `BIP033-P2`–`P4`: predicate-free pure-`SLL` `tensor` grammar & unified `of (...)` type/shape application, `DimAlgebra` (polynomial + `org.babblelang.ir.egraph` solver with `D == H * K` constraints), directional label-preserving axis labels, `dyn` narrowing / `withDims`, `java.base`-only strided runtime & `TensorBackend` SPI (including its optional compiled-region hook), strict linear `unique` tracking on immutable tensors, scalar + labeled-subset broadcasting, reductions, `matmul`/`matmulAccum`, and compile-time checked `einsum`/`contract`.
  - `BIP033-P5`–`P6`: structured `HIR` tensor nodes, `-O1`/`-O2` elementwise loop fusion, E-graph view simplification, small-tensor SROA (`O9`), FBIP `TensorReuse` (`O10`), pure-region lowering readiness for optional StableHLO/XLA backends, and a dimensionally-safe micro-Transformer forward-pass milestone in `examples/`.
- **Exit criteria:** 100% pure-`SLL` parsing, `.batest.md` differential & `HIR`/`wat` goldens across all modes, `RuntimeBoundaryTestCase` (`java.base`-only), and byte-identical micro-Transformer output across `interpret`, `-O0`, `-O1`, `-O2`, and `babblec` AOT jar.

### RM025 — JDK 25 & 27 CI legs

Catch drift on newer JDKs as soon as it appears, without waiting for the editions. JDK 27 already changed what the bytecode analyzer infers: since JDK 22, `Throwable` constructors read a Flight Recorder field, which made every exception constructor `io` until curated axioms restored the JDK 21 effects. A JDK 25/27 leg would have caught that at once, which is why `BIP018-D4` exempts `BIP018-P0`.

- **Spans:** `BIP018`, `BIP019`, `BIP030`
- **Deliverables:** `BIP018-P0`: JDK 25 and JDK 27 CI legs, and axioms for `java.lang.IO`, `Gatherer`s and `java.lang.foreign`.
- **Exit criteria:** the suite green on JDK 21, 25 and 27, and `babble.axioms.report` reviewed on each.

### Backlog awaiting a BIP

Planned work no BIP specifies yet, gathered from decisions of implemented BIPs, the [README](../../README.md)'s planned features and ray-tracer lessons, and [AGENTS.md](../../AGENTS.md)'s known issues. An item a milestone needs gets its BIP when that milestone starts; the others can be proposed at any time.

| Item | Source | Needed by |
|---|---|---|
| Standard library `std/...` and a module search path (`babble.path`) | `BIP005-D5`, `BIP006-I3`, `BIP042-Q11`, `BIP043`, [README](../../README.md) | `RM016` (`std/foreign`), `RM017` (`std/parallel`) |
| Destructuring definitions, including `for (k, v) in m` | `BIP005-D3`, `BIP013` §8 (can reuse `BIP038` patterns) | — |
| Babble `sealed interface` and `enum` declarations | `BIP038-D3` (the `permittedSubtypes` hook of its exhaustiveness checker) | — |
| `yield` generator functions | `BIP013`, [README](../../README.md) | — |
| Bare names for a class's own members in its body | [README](../../README.md) ray-tracer lessons | — |
| Structural object types | `BIP003` §6, `BIP002-D13` | — |
| Indexing and slice syntax on `array of T`, `list`, `map`, `string` and `tensor` | `BIP008` §5.1, `BIP033` §12 (`BIP020` has `get`/`set`; `BIP031` has ranges for slices) | — |
| Functional automatic differentiation (`grad`, `valueAndGrad`, `vjp`, `jvp`) over immutable tensors | `BIP033-D13`, `BIP033` §10.3, §12 | — |
| Optional StableHLO / XLA (PJRT) region backend and `BIP018` SIMD/FFM tensor backends (`std/nn`, quantized dtypes) | `BIP033` §9.2, §10.2, §12, `BIP018` | — |
| More user-friendly error reports | [README](../../README.md) | — |
| `babblec` Maven goal and incremental `babblec` | `BIP006-D8`, `BIP001` §9, `BIP010-D3` | — |
| GraalVM native-image packaging | `BIP006` §9 | — |
