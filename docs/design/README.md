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

### Relationship graph conventions

Whenever a BIP is added, changes status, or adds a dependency/amendment/supersession, update the [BIP relationship graph](#bip-relationship-graph) using these rules:

- **Layout & nodes:** `flowchart BT` (foundations at the top, newer proposals below). Every BIP has a two-line node (`BIP###["BIP###\nShort title"]`, or stadium pill `BIP###(["..."])` for reference/informational BIPs) and a `click BIP### "bip###_slug.md"` link.
- **Status colors** (assign each node to exactly one Mermaid `class`; always keep explicit `color:` so labels stay legible in both light and dark themes):

|     Class     |   Color    |                                        Style                                        |                                  When to use                                  |
|---------------|------------|-------------------------------------------------------------------------------------|-------------------------------------------------------------------------------|
| `implemented` | Green      | `fill:#d4edda,stroke:#2e7d32,stroke-width:1.5px,color:#1b4332`                      | Fully implemented.                                                            |
| `partial`     | Yellow     | `fill:#fff3cd,stroke:#c69500,stroke-width:1.5px,color:#533f03`                      | Partially implemented (`BIP###-I#` landed and `BIP###-P#` or open work left). |
| `decided`     | Red        | `fill:#f8d7da,stroke:#c62828,stroke-width:1.5px,color:#6b111a`                      | All questions settled (`BIP###-D#`), implementation planned (`BIP###-P#`).    |
| `draft`       | Dashed red | `fill:#fdecef,stroke:#c62828,stroke-width:1.5px,stroke-dasharray:5 3,color:#6b111a` | Draft with open `BIP###-Q#` questions.                                        |
| `obsolete`    | Grey       | `fill:#e2e3e5,stroke:#6c757d,stroke-width:1.5px,color:#383d41`                      | Superseded or replaced as a whole.                                            |
| `reference`   | Blue pill  | `fill:#d6e9f8,stroke:#1565c0,stroke-width:1.5px,color:#0d3c61`                      | Active informational or reference specification (stadium node `([...])`).     |

- **Relationship arrows** (always directed from the newer or downstream BIP `A` to the earlier or upstream BIP `B`; never add duplicate edges between the same pair):

| Relationship |     Mermaid syntax      |                                                       Meaning & maintenance rule                                                        |
|--------------|-------------------------|-----------------------------------------------------------------------------------------------------------------------------------------|
| Depends on   | `A --> B`               | `A` directly depends on `B`. Transitively reduce redundant `-->` edges to keep the graph readable, and keep `-->` acyclic.              |
| Amends       | `A -.->\|amends\| B`    | `A` extends, refines, redesigns, or retires specific parts or decisions of `B`, while `B` remains active (`B` stays its current color). |
| Supersedes   | `A ==>\|supersedes\| B` | `A` replaces `B` as a whole, marking `B` as `obsolete` (grey).                                                                          |

## Where Babble stands

- **Execution:** a tree-walking interpreter (the reference implementation) and a compiler to JVM bytecode through a unified typed `HIR` (`-O0`, `-O1` default, `-O2` with `HirSccpPass` disjoint-interval `IntBounds` CVRP & WebAssembly 3.0 BCE (`BIP047-I1`–`I5`), dominator-scoped `HirAeGraphPass`, and E-graph `PipelineRewritePass`), ahead-of-time jars (`babblec`), and WebAssembly 3.0 (`-O1` and `-O2`), all over a `java.base`-only runtime.
- **Language:** classes, `record`s, objects and interfaces with dedicated `init` constructors (`BIP040`) and two-way Java interop; modules; `for` loops with `break` and `continue`; `try`/`catch`/`finally`; expression-oriented `match` pattern matching with exhaustiveness, destructuring, and `x in c` / `x not in c` membership operators (`BIP038`); optional, named, variadic and overloaded arguments; self tail calls; immutable `def` and mutable `var`; multiline and raw strings.
- **Types:** mandatory static typing with nullables (`T?`, `T!`), unions, intersections, generics, aliases and flow-sensitive narrowing, over nine core scalars, five core collections, `array of T` and covariant `range of T` (`lo..hi`, `lo..<hi`, floored `mod` and `//`).
- **Effects:** inferred, pure-by-default effects and algebraic properties, ownership (`unique`, `frozen`), termination checking, and curated or bytecode-inferred axioms for Java code.
- **Tooling:** an interactive mode, a formatter, a static `-dev-server`, `.batest.md` specifications run in every mode with `HIR`/`wat` goldens, `babble equivalent` blocks (`BIP029-I6`) and a coverage gate across 6 scopes (80%+ line and branch from `.batest.md` alone, 90% combined with the Java unit tests, branches ratcheted up to it), plus `-crib` (`BIP041-I1`–`I5`) for millisecond multi-mode execution and JDWP coverage probing.

## BIP index

### Implemented

|    BIP     |                                                                     Title                                                                      |    Date    |             Landed in              |                                                                                                                                                                                                                                                                                                                                                                                                           Summary                                                                                                                                                                                                                                                                                                                                                                                                           |
|------------|------------------------------------------------------------------------------------------------------------------------------------------------|------------|------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP001** | [Compiling Babble to JVM bytecode](bip001_bytecode-compiler.md)                                                                                | 2026-10-11 | `RM001`, `RM003`                   | The ASM compiler, then typed unboxed code and static dispatch, and JVM interfaces. Its CLI landed as `BIP006-I4`–`I6`; the Maven goal is in the backlog (`BIP006-D8`).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                      |
| **BIP002** | [The Babble object model](bip002_object-model.md)                                                                                              | 2026-10-11 | `RM003`, `RM006`                   | Classes, `record`s, objects, interfaces with default methods, and two-way Java interop.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                     |
| **BIP003** | [The type system](bip003_type-system.md)                                                                                                       | 2026-10-24 | —                                  | Superseded by `BIP008`, except the runtime checks of `BIP003-D9` at `as` casts and Java boundaries. Structural object types (§6) are in the backlog.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                        |
| **BIP004** | [The interactive mode](bip004_repl.md)                                                                                                         | 2026-11-10 | —                                  | Nested session scopes with per-input inference, line editing, history, completion, `:load` and `:type`.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                     |
| **BIP005** | [Modules](bip005_modules.md)                                                                                                                   | 2026-11-11 | —                                  | File modules with `export` and `import`. Destructuring (`BIP005-D3`) and a search path (`BIP005-D5`) are in the backlog.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                    |
| **BIP006** | [Module sources and ahead-of-time compilation](bip006_module-sources-and-aot.md)                                                               | 2026-11-14 | —                                  | `ModuleSource`s and `babblec`, whose reproducible jars run on a plain JRE. A Maven plugin and incremental builds are in the backlog (`BIP006-D8`); native compilation (including GraalVM native-image evaluation) is covered by `BIP050`.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   |
| **BIP007** | [Function effects and algebraic properties](bip007_effects.md)                                                                                 | 2026-11-14 | `RM002`, `RM007`                   | Inferred and checked effects (`pure`, `nothrow`, …) and algebraic properties (`idempotent`, `associative`, …), `axiom` contracts, `unique`/`frozen` ownership, `@TERMINATING`, and axiom fuzzing. `threadsafe` (§10) is specified in `BIP043` (`RM017`).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                    |
| **BIP008** | [Removing dynamic typing](bip008_static-typing.md)                                                                                             | 2026-11-16 | —                                  | Mandatory static typing: `any`, `T?`, unions, narrowing, generics and call-site inference. Indexing syntax (§5.1) is in the backlog.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                        |
| **BIP009** | [Systematic interpreter and compiler test coverage](bip009_test-coverage.md)                                                                   | 2026-11-17 | —                                  | Differential specifications run in every mode, behind a JaCoCo coverage gate (`-Pbatest`). `BIP029` redesigned the format.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  |
| **BIP010** | [Simplify and refactor the type checker](bip010_type-checker-simplification.md)                                                                | 2026-11-18 | `RM004`                            | Split `TypeChecker` into focused collaborators (`TypeAlgebra`, `CallSolver`, `SlotInference`, …), from 6,828 to 2,154 lines, with no change in behavior.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                    |
| **BIP011** | [Babble core types](bip011_core-types.md)                                                                                                      | 2026-11-18 | `RM005`                            | Nine core scalars, five `java.util` collections plus `entry`, Java nullability alignment, and invariant mutable generics with `borrow` covariance.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                          |
| **BIP012** | [Babble grammar improvements](bip012_grammar-improvements.md)                                                                                  | 2026-11-19 | `RM006`                            | A predicate-free LL(1)/LL(2) grammar (`fn`, `of` generics, `record`) parsed in pure `SLL`.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  |
| **BIP013** | [Iterator support and `for` loops](bip013_iterators.md)                                                                                        | 2026-11-19 | `RM009`                            | `for x in xs then (...)` over arrays, `Iterable`s, `Iterator`s and Babble iterables, with `break [expr]` and `continue`.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                    |
| **BIP014** | [Compiler optimization passes](bip014_optimization-passes.md)                                                                                  | 2026-11-19 | `RM010`, `RM012`, `RM013`, `RM015` | Typed `HIR` and `-O1` Nanopass optimizer (`RM010`), e-graph core (`RM012`), `record` SROA/FBIP (`RM013`), unified structured `HIR` `-O2` (`BIP039`), and `O12` E-graph pipeline & algebraic loop rewrites (`RM015` / [BIP042](bip042_egraph-pipeline-rewrites.md)).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |
| **BIP016** | [Consolidating effect annotations](bip016_consolidating-effect-annotations.md)                                                                 | 2026-11-19 | `RM008`                            | Pure-by-default effects with a small opt-out vocabulary (`io`, `volatile`, `mut`, `shared`, `unique`), and return-through-borrow.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                           |
| **BIP017** | [Higher-order function effects (`fn calling f`)](bip017_higher-order-function-effects.md)                                                      | 2026-11-19 | `RM009`                            | `fn calling f` forwards a callback's effects through higher-order functions, across modules, interfaces and function values.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                |
| **BIP019** | [Refactoring Babble axioms](bip019_refactoring-axioms.md)                                                                                      | 2026-11-20 | —                                  | Every built-in assumption moved into `src/main/java/org/babblelang/axioms/`, with structured `axiom` syntax and a bytecode effect analyzer on by default.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   |
| **BIP020** | [Array types](bip020_array-types.md)                                                                                                           | 2026-11-21 | —                                  | `array of T` over plain JVM arrays, and compiled classes that extend `java.lang.Object`.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                    |
| **BIP021** | [Optional, variable, generic and overloaded arguments](bip021_optional-variadic-overloaded-arguments.md)                                       | 2026-11-21 | —                                  | Optional, named and keyword-only arguments, Java varargs, generic functions, `xs: T...` and `...e` spread, and closed `overload` sets.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                      |
| **BIP022** | [Intersection types](bip022_intersection-types.md)                                                                                             | 2026-11-21 | `RM011`                            | `A & B` over interfaces, with narrowing, overload meets and Java multi-bound type variables.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                |
| **BIP023** | [Type aliases](bip023_type-aliases.md)                                                                                                         | 2026-11-21 | —                                  | Transparent, generic `def Name = type T` aliases.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                           |
| **BIP024** | [Self tail calls](bip024_tail-calls.md)                                                                                                        | 2026-11-22 | —                                  | Self tail calls in constant stack space, and `forever` to acknowledge code that never ends (`forever (...)` since `BIP048-D10`).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                            |
| **BIP025** | [Compiling Babble to WebAssembly](bip025_compile-to-wasm.md)                                                                                   | 2026-11-22 | `RM018`                            | Whole-program compilation to WebAssembly 3.0 (WasmGC) for Node.js and browsers, passing every portable `.batest.md` case at `-O1` and `-O2` and rendering Argon byte for byte.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                              |
| **BIP027** | [Tackling complexity in the compiler](bip027_tackling-complexity-in-the-compiler.md)                                                           | 2026-11-22 | `RM012`                            | Broke up the compiler's monoliths under 2,000-line ceilings and rebuilt effect, algebraic and termination analysis on a shared e-graph.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                     |
| **BIP028** | [Exception handling (`try`, `catch`, `finally`)](bip028_exception-handling.md)                                                                 | 2026-11-23 | —                                  | Expression-oriented `try`/`catch`/`finally`/`throw`, a core `exception` type, and direct JVM exception propagation.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |
| **BIP029** | [`.batest.md` v2 format and unified IR golden testing](bip029_batest-v2-and-ir-goldens.md)                                                     | 2026-11-23 | —                                  | The Markdown-based test format, with canonical `HIR` and `wat` golden assertions (`MIR` retired by `BIP039`), `babble equivalent` blocks (`BIP029-I6`) that compare a case's optimized `HIR` with a hand-written Babble program, and backend-scoped outcome blocks (`backend:jvm` / `backend:wasm`) for known JVM / WebAssembly divergences.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                |
| **BIP030** | [Axiom nullability and inferred effects](bip030_axiom-nullability-and-inferred-effects.md)                                                     | 2026-11-23 | —                                  | `class notnull` and `T!` in axioms, so curated nullness no longer hides inferred effects.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   |
| **BIP031** | [First-class ranges (`range`), modulo (`mod`) and integer division (`//`)](bip031_ranges.md)                                                   | 2026-11-24 | `RM019`                            | Covariant `range of T` (`lo..hi`, `lo..<hi`), stepped/reversed progressions, floored `mod` and `//`/`//=`, `@TERMINATING` certification, allocation-free counted `for` loops, E-graph laws, and `-O1`/`-O2`/Wasm 3.0 lowering.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                              |
| **BIP034** | [Immutable `def` and mutable `var` bindings](bip034_immutable-def-and-mutable-var.md)                                                          | 2026-11-25 | —                                  | Non-reassignable `def` and explicit `var`, which make top-level reads pure, let closures capture by value, and allow `ACC_FINAL` fields.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                    |
| **BIP037** | [Babble test hygiene](bip037_babble-test-hygiene.md)                                                                                           | 2026-11-26 | —                                  | Consolidates testing guidelines into `src/test/AGENTS.md`, retires `src/test/babble/` and `ScriptTestCase` in favor of `.batest.md`, consolidates `org.babblelang.compiler` tests into 2 JVM-internal classes with behavioral/IR coverage in `src/test/batest/`, and extends `FormatterTestCase` to `.batest.md`.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                           |
| **BIP038** | [Pattern matching (`match`)](bip038_pattern-matching.md)                                                                                       | 2026-11-25 | `RM024`                            | Expression-oriented `match x case <pattern> [if <guard>] then (...) else (...)` with explicit `def` bindings, value/relational/range/`in` patterns and `x in c` / `x not in c` operators, Babble & Java `record` and `list`/`array` destructuring, Maranget compile-time exhaustiveness & reachability, effect/ownership/`SCP` integration, JVM jump tables, `-O1` folding/SROA, `-O2` SCCP folding, and Wasm `br_table`.                                                                                                                                                                                                                                                                                                                                                                                                   |
| **BIP039** | [MIR deorbitation](bip039_mir-deorbitation.md)                                                                                                 | 2026-11-26 | —                                  | Unified `HIR` and `MIR` into a single enriched structured `HIR` (`IrEffect`/`AliasClass`, `Narrow`, `Convert`/`Widen`, `HirLiveness`, `HirPredicateReorder`, full `HirLicm`/`HirDce`, `HirSccp`, dominator-scoped `HirAeGraph`, `HirSlotAllocator`, statement-position `valueNeeded`), unlocked `-O2` for WebAssembly 3.0, and retired all 29 legacy MIR files + `IrTier.MIR`.                                                                                                                                                                                                                                                                                                                                                                                                                                              |
| **BIP040** | [Constructors (`init`)](bip040_constructors.md)                                                                                                | 2026-11-27 | —                                  | Dedicated `init` constructor clauses (`[private] init [effects] [(params) ->] ( body )`), declarative `class`/`record`/`object` bodies, uninitialized `def`/`var` fields, closed `BIP021` constructor overloading, `this(...)` delegation with pre-delegation locals, static `FieldInitAnalysis` definite/single-assignment checking, pure-by-default `BIP016`/`BIP017` constructor effects, direct JVM `<init>` with `ACC_FINAL` on all `def` fields, and WasmGC local-staged immutable `(field T)` lowering (`BIP040-I1`–`I5`).                                                                                                                                                                                                                                                                                           |
| **BIP042** | [E-Graph pipeline & algebraic loop rewrites](bip042_egraph-pipeline-rewrites.md)                                                               | 2026-11-27 | `RM015`                            | Completed `BIP014-I5` Half B (`O12`) independently of a standard library via Lift → Saturate → Extract → Lower over `org.babblelang.ir.egraph` (`injective`/`monotone` `AlgebraicRules`, cross-statement `HirAeGraphPass` cancellation, 11-op `PIPE_*` E-node dialect, monotonic selectivity-weighted `EGraph.CostModel`, declarative `PipelineRules` `R1`–`R8`, and `PipelineRewritePass` at `-O2` for JVM and WebAssembly 3.0) with a clean lifting seam for future `std/` combinators (`BIP042-I1`–`I4`).                                                                                                                                                                                                                                                                                                                |
| **BIP048** | [`literally` optimization guard](bip048_literally-optimization-guard.md)                                                                       | 2026-11-29 | `RM026`                            | Expression-level `literally ( ... )` optimization barrier (`LITERALLY NL* block`, pure `SLL`, aligning `forever` to `FOREVER NL* block`) that preserves its body at exact `-O0` HIR under `-O1`/`-O2`, acts as an opaque, DCE/CSE/LICM-immune value boundary to surrounding code with a strict outer-constant wall, remains transparent to `BIP008` types and `BIP016` effects, prints as `(literally ...)` in canonical HIR goldens, and lowers with zero runtime overhead to `Interpreter`, JVM bytecode, and WebAssembly 3.0.                                                                                                                                                                                                                                                                                            |
| **BIP051** | [Standard library (`std/...`) and module search path (`babble.path`)](bip051_standard-library.md)                                              | 2026-11-30 | `RM031`                            | Small, self-contained, strictly acyclic 4-layer standard library across 11 modules (`std/atoms`, `std/math`, `std/text`, `std/collections`, `std/func`, `std/ffi` with `c`/`jvm`/`js`/`wasi`, `std/sys`, `std/time`, `std/io`, `std/net`, `std/parallel` in `BIP043`) with prerequisite native C/Java bitwise operators (`BIP051-I0`), Perceus + ORC cycle-GC native readiness (`BIP050`), static compile-time target-overlay resolution (`*.jvm.ba`/`*.wasm.ba`/`*.native.ba`/…), `babble.path` (`-I`) override & user `.ba` fallback, contextual `io` keyword, bit-exact `fdlibm` `std/math`, closed enum-pattern error kinds, acyclic pure-Babble Wasm/Native collections, `StdContractTestCase` parity checks, and `BIP042` `std/func` pipeline fusion (`BIP051-I0`–`I6`).                                              |
| **BIP052** | [Unified `CallContract`, capture-carrying origins, and formal effect-checker architecture](bip052_unified-call-contract-and-effect-checker.md) | 2026-11-30 | `RM032`                            | Rebuilt Babble's intra-procedural effect and ownership checker around one AST-free, reflection-free `CallContract` semilattice (`SlotMode` adopted across `CallableSummary`/`JavaCallProfile`, `ReturnRecipe`, `CallbackClause`) and single 8-step `CallTransfer.apply(...)` + `CallbackTransfer`, per-capture `CaptureInfo` (`List<CapturedSlot>`) on `Reachability.Origin` (retiring `boundMethodReceivers` and requiring `mut` at bound `mut` method selection), `curated.ba` Java SAM callback axioms, lifetime-separated `EffectFlowState` + `EffectEscapeRules` (retiring `CallEffectAnalyzer`, `JavaCallResultOrigins`, `StoredValueEscapes`, and `BranchValueJoins`), strict $\top$-default on unknown/union callables, and Tier 3 property tests of 8 formal soundness laws (`BIP052-I1`–`I6`, after `BIP036-I1`). |

### In progress

|    BIP     |                                                                       Title                                                                       |    Date    |                                                                                                                        Status                                                                                                                        |                                                                                                                                                                                                                                                                                                                                                                                      Summary                                                                                                                                                                                                                                                                                                                                                                                       |
|------------|---------------------------------------------------------------------------------------------------------------------------------------------------|------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP015** | [Keeping the AST in the front end](bip015_ast-in-the-front-end.md)                                                                                | 2026-11-19 | Draft (`BIP015-Q1`, `Q3`–`Q8` open; `Q2` moot)                                                                                                                                                                                                       | Keeps the AST on the front-end side, with every later stage on the compiler's own intermediate representations; within that, whether the front end keeps ANTLR4, puts a Babble-owned AST behind it, or replaces it, for example with a hand-written parser. Decided first in `RM014` ahead of `BIP026-P2`.                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |
| **BIP018** | [Tracking Java improvements](bip018_tracking-java-improvements.md)                                                                                | 2026-11-20 | Decided (`BIP018-P0`–`P4` planned; `BIP018-D8` superseded by `BIP020-D18`)                                                                                                                                                                           | Babble editions that track JDK LTS releases, a multi-module split, a Class-File API backend and `babblec -target N`. Unblocked now that `BIP014` is complete (`RM025`, `RM016`, `RM017`).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                          |
| **BIP026** | [Multiline strings and string templates](bip026_multiline-strings-and-string-templates.md)                                                        | 2026-11-22 | Partially implemented (`BIP026-I1` landed; `BIP026-Q4`–`Q10` → `BIP026-P2`–`P5` planned)                                                                                                                                                             | Multiline and raw strings landed (`BIP026-I1`). String templates (`t"..."`, lazy placeholders, evaluation policies) remain (`RM014`).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                              |
| **BIP032** | [The Great Escape — adversarial search for inconsistencies in Babble types and effects](bip032_the-great-escape.md)                               | 2026-11-24 | Partially implemented (`BIP032-P1` quarantine & 23 red-team rounds landed; Tier 3 property suites and `BIP032-P2`–`P4` planned)                                                                                                                      | Quarantine plumbing and 23 red-team/remediation rounds are locked into 16 `src/test/batest/soundness/` suites (`1` open jailbreak, a tracked design trade-off); Tier 3 white-box property tests, runtime canary oracles, and the delta-minimizing `-Pescape` soundness fuzzer remain (`RM021`).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                    |
| **BIP033** | [Tensors as core types with dimensional safety](bip033_tensors.md)                                                                                | 2026-11-25 | Decided (`BIP033-P1`–`P6` planned)                                                                                                                                                                                                                   | Core `float16`/`bfloat16` scalars and immutable `tensor of (DType, ...)` types with static/symbolic/dynamic/labeled shapes, E-graph algebraic dim solving, scalar + labeled-subset broadcasting, `matmul`/`einsum`, `unique` FBIP reuse, and a `java.base` strided runtime behind `TensorBackend` SPI (with a compiled-region hook for optional StableHLO/XLA PJRT backends) (`RM023`).                                                                                                                                                                                                                                                                                                                                                                                            |
| **BIP035** | [`babblebabble`: a Babble interpreter written in Babble](bip035_babblebabble.md)                                                                  | 2026-11-25 | Partially implemented (`BIP035-I1`–`I5` implemented; optional `BIP035-P6` planned)                                                                                                                                                                   | First-class pure-Babble interpreter in `src/main/babble/babblebabble/` (19 `WASM_BARE`-clean core modules + 3 host wrappers, dogfooding `BIP051` `std/text`, hand-written lexer/Pratt parser/evaluator covering `BIP048` and `BIP051` bitwise ops/`std/...`, `org.babblelang.babblebabble` host adapter, `Mode.BABBLEBABBLE`, opt-in `-crib` mode, `-Pbabblebabble` profile), achieving 100% parse parity, 0 divergences on portable `.batest.md` specs, byte-identical `examples/raytracer/raytracer_ppm.ba` PPM output, meta-circular Level-2 "`babblebabblebabble`" self-hosting, and `BIP025` Wasm 3.0 `-O1`/`-O2` playground compilation served via `-dev-server`; optional `BIP035-P6` self-hosted static type checker remains (`RM022`).                                    |
| **BIP036** | [Compiler simplification, front-end data model and god-class splits](bip036_compiler-simplification-and-god-class-splits.md)                      | 2026-11-25 | Partially implemented (`BIP036-I1`, `I3`, `I7`, `BIP036-P6` effect split via `BIP052`, & Wasm/lowering splits landed; `BIP036-P5` wiring, `P6` `EffectAstExtractors`, `P8` `WasmObjectSystem`, `P9` remaining; `BIP036-P2`/`P4` retired by `BIP039`) | Zero files exceed `2,000` LOC (`GRANDFATHERED_CEILINGS` empty), `TypeChecker.resetPass()` retired (`FileFacts`, `TypingPass`, `TypingResults`, `DiagnosticSink`), and `EffectBodyWalker`/`CallEffectAnalyzer` unified by `BIP052`; remaining work wires `LoweringAnalyzer` to `TypingResults`, splits `EffectAstExtractors`/`WasmObjectSystem`/`AxiomData`, and locks in a universal `<= 1,500`-line ceiling ahead of `BIP015` Option 2 (`RM020`).                                                                                                                                                                                                                                                                                                                                 |
| **BIP041** | [`-crib`: fast isolated HTTP `.batest.md` runner](bip041_crib-server.md)                                                                          | 2026-11-27 | Partially implemented (`BIP041-I1`–`I5` implemented; `BIP041-P6` planned)                                                                                                                                                                            | Loopback HTTP server (`Main -crib`, `POST /crib?<options>`, `GET /health`, `POST /recycle`, zero new Maven deps via `jdk.httpserver`) running `.batest.md` payloads across `interpret`, `-O0`, `-O1`, `-O2`, and optional `wasm-O1`/`wasm-O2` in a warm, poison-audited, killable worker JVM pool (~10–50 ms/trial), plus `BIP041-I5` JDWP fast coverage probes (`probe=Class:line`); `BIP041-P6` (exact branch credit from suite baselines) remains (`RM021`).                                                                                                                                                                                                                                                                                                                    |
| **BIP043** | [Verified structured parallelism (`Send`, `Sync`, `threadsafe`, `parallel`, `std/parallel`)](bip043_parallelism.md)                               | 2026-11-28 | Draft (`BIP043-D1`–`D9` settled; `BIP043-Q1`–`Q6` open; `BIP043-P1`–`P6` planned)                                                                                                                                                                    | Structured data & task parallelism with auto-derived erased `Send`/`Sync` marker interfaces, pure-by-default `threadsafe` effect inference, scoped `unique` borrowing & disjoint in-place parallel mutation, minimal `parallel (def ...) [then (...)]` fork-join, `std/parallel` combinators, thread-safe `Interpreter`, adaptive `PlatformRuntime` chunking, and portable sequential Wasm 3.0 lowering (`RM017`).                                                                                                                                                                                                                                                                                                                                                                 |
| **BIP046** | [Formal verification strategies for Babble](bip046_formal-verification-strategies.md)                                                             | 2026-11-28 | Draft (`BIP046-Q1`–`Q6` open; `BIP046-P1`–`P4` tentative)                                                                                                                                                                                            | Survey and strategic blueprint for formally verifying Babble across its pipeline (`BIP044` static hierarchies, `AlgebraicRules`/`PipelineRules`/`IntBounds` SMT verification, Featherweight Babble VGD oracle, and pre-implementation DRF / TLA+ verification of draft `BIP043` parallelism) (`RM028`).                                                                                                                                                                                                                                                                                                                                                                                                                                                                            |
| **BIP047** | [Scalar bounds (two-layer interval-with-holes analysis & bounded scalar types)](bip047_scalar-bounds.md)                                          | 2026-11-28 | Partially implemented (Layer 1 `BIP047-I1`–`I5` implemented; Layer 2 `BIP047-P6`–`P7` planned; `BIP047-D1`–`D20` settled)                                                                                                                            | Two-layer scalar bounds over one wraparound-sound `IntBounds` domain (generalized to canonical disjoint closed intervals ≤ 16 in `BIP047-I5`): Layer 1 (`BIP047-I1`–`I5`) shipped `-O2` CVRP, `BIP031` range-literal bound derivation, `NarrowKind.BOUNDS` guard anchoring, symbolic `0 <= i < arr.size()` WebAssembly 3.0 BCE, `nothrow`-gated LICM/DCE/CSE, inline `div_u`/`rem_u`/`IDIV`/`IREM`, axiom `nonneg`/`positive`/`nonzero` modifiers, and `TypedModuleSummary` return bounds; Layer 2 (`BIP047-P6`–`P7`) adds pure-`SLL` bounded scalar types (`int(> 0, != 5)`, `int(0..<100)`), derived `range of T` typing, `BIP038` `match` exhaustiveness, and `BIP019` axioms (`RM027`).                                                                                        |
| **BIP049** | [Stack traces, debug information, diagnostics & deterministic obfuscation](bip049_debug-info-stack-traces-and-diagnostics.md)                     | 2026-11-30 | Draft (`BIP049-D1`–`D10` settled; `BIP049-Q1`–`Q5` open; `BIP049-P1`–`P6` planned)                                                                                                                                                                   | Three-tier debug/release/obfuscation architecture (`-dbg`, readable default release, opt-in `-obfuscate`): demangled multi-frame Babble stack traces by default in CLI/AOT/REPL with `Interpreter` oracle parity, `InlineChain` cross-module attribution fix + SMAP/inline-frame reconstruction at `-O1`/`-O2`, Babble-level JVM `LocalVariableTable` and Wasm `name` + Source Map v3 (`.wasm.map`), auto-TTY rich source diagnostics (`DiagnosticRenderer`), and deterministic `-obfuscate` (ProGuard-style `-keep` rules, dense synthetic lines, Build ID) with zero-mapping-file `babble -deobfuscate` from a matching commit checkout (`RM030`).                                                                                                                               |
| **BIP050** | [Compiling Babble to native](bip050_compiling-to-native.md)                                                                                       | 2026-11-30 | Draft (`BIP050-Q1`–`Q7` open; `BIP050-P1`–`P5` tentative)                                                                                                                                                                                            | Options survey and architectural blueprint for standalone native compilation evaluating five strategies (JVM + GraalVM Native Image, WebAssembly 3.0 + Wasmtime/WAMR/Wasmer AOT, `HIR` transpilation to Go/C++23/Rust/C23, pure-Java `HIR` → textual LLVM IR `.ll` + `clang`/`lld`, and a custom pure-Java native backend) against fast cold start, peak Argon/`BIP033` throughput, `x86-64`, `ARM64`, implicit SIMD auto-vectorization, and stretch `ESP32` / GC-free subset support; recommends direct textual LLVM IR with phased pluggable memory management (Boehm GC → Perceus RC + ORC cycle collector → static `-gc none`), Compact Strings, uniform explicit error-return exceptions, generalized `BIP025` Portable Core, and zero-grammar-change C FFI axioms (`RM029`). |
| **BIP053** | [Sound Babble core: 2×3 reference capabilities, `AliasHeap`, and canonical `TypedTree`](bip053_unified-capabilities-alias-heap-and-typed-tree.md) | 2026-12-01 | Draft (`BIP053-D6`, `D7`, `D9` settled, `BIP053-Q1` → `D9`; `D1`–`D5` revised and `D10`–`D11` proposed 2026-12-02, awaiting review; `BIP053-Q2` → (c); `BIP053-I1` implemented, `BIP053-P2`–`P3` planned)                                            | Babble's own type and effect system made sound in isolation, with Java reaching it only through `CallContract`s from an external provider: a canonical AST-free structured `TypedTree` unifying all five front-end analyzers and `HirBuilder` (`BIP053-I1`); a finite-height `AliasHeap` points-to/region graph with sound strong field updates (`BIP053-P2`); and a 2×3 `{const, mut} × {unique, @BORROWED, shared}` capability grid with transfer and view relations, viewpoint adaptation, and an `AliasHeap`-gated `freeze`, retiring `frozen`, `Bridge 3`, and `readOnlyNarrowedKeys` (`BIP053-P3`) (`RM033`).                                                                                                                                                                |
| **BIP054** | [Java interop on a sound core: unverified by default, pockets of verification](bip054_java-interop-on-a-sound-core.md)                            | 2026-12-02 | Draft (`BIP054-D1`–`D2` settled, moved from `BIP053`; `D3`–`D4` proposed; `BIP054-Q1`–`Q8` open; `BIP054-P1` planned, `P2`–`P4` tentative)                                                                                                           | Java callees get the top contract unless a pocket narrows it, each fact labelled verified (Babble-compiled classes, bytecode analysis, runtime boundary checks) or trusted (curated axioms); first phase: declarative `unordered`/`aliasesElements` JDK axioms, bytecode-inferred `throwsJavaError`, and the `AxiomParser`/`AxiomData` split (`BIP054-P1`, `BIP036-P9`) (`RM034`).                                                                                                                                                                                                                                                                                                                                                                                                 |
| **BIP055** | [Multi-module Maven split and `babble-maven-plugin`](bip055_multi-module-maven-and-babble-plugin.md)                                              | 2026-12-03 | Decided (`BIP055-D1`–`D9` settled; `BIP055-P1`–`P5` planned)                                                                                                                                                                                         | Splits Babble into an 8-module Maven reactor (`babble-runtime` with `java.base`-only `module-info.java` and `org.babblelang.effects`, `babble-core` with `std/` and `ServiceLoader` backend SPIs, `babble-backend-jvm`, `babble-backend-wasm`, `babble-cli`, standalone `babble-crib`, `babble-maven-plugin`, and `babble-tests` with `-Pbatest` `jacoco:report-aggregate`), delivers a `javac`-style `babble-maven-plugin` (`compile`, `test-compile`, `package-jar`, `compile-wasm`, `format`, `format-check`, isolated project `ClassLoader`, phased incrementalism), and dogfoods it via standalone `examples/raytracer/pom.xml` and `examples/babblebabble/pom.xml` (amending `BIP035-D2`) (`RM035`).                                                                         |
| **BIP056** | [Enumerations (`enum`)](bip056_enums.md)                                                                                                          | 2026-12-04 | Decided (`BIP056-D1`–`D14` settled; `BIP056-P1`–`P5` planned)                                                                                                                                                                                        | First-class closed nominal `enum` declarations — both symbolic (`enum (...)`) and value-backed (`enum of T (...)`, including heterogeneous unions like `enum of int \| string` and deeply immutable `record`s, with distinct backing values and explicit constant aliases `def ALIAS = CANONICAL` excluded from `values()` and accepted by `valueOf()`), with methods, `implements`, optional `static (...)`, declaration-order total ordering with smart `ValueOrder` compiler delegation, exhaustive `BIP038` `match` checking (including relational patterns), real JVM `java.lang.Enum` + `TABLESWITCH`, WebAssembly 3.0 WasmGC struct singletons + `br_table`, `-O1`/`-O2` constant/bounds/E-graph optimizations, and `std` `*ErrorKind` migration (`RM036`).                 |

### Reference / Informational

|    BIP     |                                                     Title                                                     |    Date    |                   Status                    |                                                                                                                                                                                                                             Summary                                                                                                                                                                                                                             |
|------------|---------------------------------------------------------------------------------------------------------------|------------|---------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP044** | [Babble hierarchies — data types, reference capabilities, and function effects](bip044_babble-hierarchies.md) | 2026-11-28 | Active (Reference)                          | Authoritative conceptual map and terminology guide unifying Babble's three static hierarchies (Data Types, Reference Capabilities, Function Effects), Layer 1 internals vs. Layer 2 syntax, variance, `ModalKindTable` mode crossing, cross-hierarchy bridges, conceptual seams, and how draft `BIP043` extends all three without adding a fourth.                                                                                                              |
| **BIP045** | [The Optimization Zoo](bip045_the-optimization-zoo.md)                                                        | 2026-11-28 | Active (Reference; `BIP045-I1` implemented) | Complete Babble-level field guide to all 50 currently implemented optimizations across 9 enclosures (plus 2 showcases) spanning the HIR Nanopass optimizer (`-O1`, `-O2`), `BIP047` scalar bounds CVRP, E-graph algebraic & pipeline rewrites, `record` SROA & FBIP reuse, lowering, JVM & WebAssembly 3.0 backends, and `babblec` AOT tree-shaking, each backed by a live `src/test/batest/zoo/` spec with Before/After Babble pairs and soundness boundaries. |

## BIP relationship graph

Dependencies are transitively reduced to direct prerequisites so the graph stays readable; every arrow points from the newer or downstream proposal to the proposal it builds on, amends, or supersedes. See [Relationship graph conventions](#relationship-graph-conventions) for the full node, color, and arrow rules when updating this diagram.

- **Colors:** **Green** — fully implemented; **Yellow** — partially implemented; **Red** — decided; **Dashed red** — draft (open questions); **Grey** — obsolete (superseded); **Blue** (pill) — active reference / informational.
- **Arrows:** solid (`-->`) — depends on; dashed (`-.->`) — amends (extends, refines, or retires part of); thick (`==>`) — supersedes.

```mermaid
flowchart BT
    BIP001["BIP001\nBytecode compiler"]
    BIP002["BIP002\nObject model"]
    BIP003["BIP003\nGradual type system"]
    BIP004["BIP004\nInteractive mode"]
    BIP005["BIP005\nModules"]
    BIP006["BIP006\nModule sources & AOT"]
    BIP007["BIP007\nEffects & algebraic props"]
    BIP008["BIP008\nStatic typing"]
    BIP009["BIP009\nSystematic .batest coverage"]
    BIP010["BIP010\nType-checker simplification"]
    BIP011["BIP011\nCore types & nullability"]
    BIP012["BIP012\nPredicate-free grammar"]
    BIP013["BIP013\nIterators & for loops"]
    BIP014["BIP014\nHIR & optimizer passes"]
    BIP015["BIP015\nAST in the front end"]
    BIP016["BIP016\nPure-by-default effects"]
    BIP017["BIP017\nHOF effects (calling f)"]
    BIP018["BIP018\nTracking Java improvements"]
    BIP019["BIP019\nRefactoring axioms"]
    BIP020["BIP020\nArray types"]
    BIP021["BIP021\nOptional/variadic/overloaded args"]
    BIP022["BIP022\nIntersection types"]
    BIP023["BIP023\nType aliases"]
    BIP024["BIP024\nSelf tail calls"]
    BIP025["BIP025\nWebAssembly 3.0 backend"]
    BIP026["BIP026\nMultiline strings & templates"]
    BIP027["BIP027\nCompiler modularity & e-graph"]
    BIP028["BIP028\nException handling"]
    BIP029["BIP029\n.batest.md v2 & IR goldens"]
    BIP030["BIP030\nAxiom nullability & effects"]
    BIP031["BIP031\nRanges, mod & //"]
    BIP032["BIP032\nThe Great Escape"]
    BIP033["BIP033\nTensors & dim safety"]
    BIP034["BIP034\nImmutable def & mutable var"]
    BIP035["BIP035\nbabblebabble interpreter"]
    BIP036["BIP036\nCompiler splits & data model"]
    BIP037["BIP037\nBabble test hygiene"]
    BIP038["BIP038\nPattern matching (match)"]
    BIP039["BIP039\nMIR deorbitation"]
    BIP040["BIP040\nConstructors (init)"]
    BIP041["BIP041\n-crib HTTP runner"]
    BIP042["BIP042\nE-graph pipeline rewrites"]
    BIP043["BIP043\nVerified parallelism"]
    BIP044(["BIP044\nBabble hierarchies (Ref)"])
    BIP045(["BIP045\nThe Optimization Zoo (Ref)"])
    BIP046["BIP046\nFormal verification"]
    BIP047["BIP047\nScalar bounds"]
    BIP048["BIP048\nliterally guard"]
    BIP049["BIP049\nStack traces & debug info"]
    BIP050["BIP050\nCompiling to native"]
    BIP051["BIP051\nStandard library (std/...)"]
    BIP052["BIP052\nUnified CallContract"]
    BIP053["BIP053\nSound core: capabilities & TypedTree"]
    BIP054["BIP054\nJava interop on a sound core"]
    BIP055["BIP055\nMulti-module Maven & babblec plugin"]
    BIP056["BIP056\nEnumerations (enum)"]

    %% Supersedes
    BIP008 ==>|supersedes| BIP003

    %% Amends
    BIP010 -.->|amends| BIP008
    BIP012 -.->|amends| BIP002
    BIP012 -.->|amends| BIP008
    BIP014 -.->|amends| BIP001
    BIP016 -.->|amends| BIP007
    BIP017 -.->|amends| BIP016
    BIP019 -.->|amends| BIP007
    BIP020 -.->|amends| BIP018
    BIP021 -.->|amends| BIP020
    BIP027 -.->|amends| BIP014
    BIP029 -.->|amends| BIP009
    BIP030 -.->|amends| BIP019
    BIP034 -.->|amends| BIP002
    BIP036 -.->|amends| BIP010
    BIP037 -.->|amends| BIP009
    BIP039 -.->|amends| BIP014
    BIP039 -.->|amends| BIP029
    BIP039 -.->|amends| BIP036
    BIP040 -.->|amends| BIP002
    BIP040 -.->|amends| BIP034
    BIP041 -.->|amends| BIP009
    BIP042 -.->|amends| BIP014
    BIP043 -.->|amends| BIP007
    BIP048 -.->|amends| BIP014
    BIP048 -.->|amends| BIP024
    BIP051 -.->|amends| BIP005
    BIP051 -.->|amends| BIP018
    BIP052 -.->|amends| BIP016
    BIP052 -.->|amends| BIP036
    BIP053 -.->|amends| BIP016
    BIP054 -.->|amends| BIP019
    BIP054 -.->|amends| BIP030
    BIP054 -.->|amends| BIP036
    BIP053 -.->|amends| BIP036
    BIP053 -.->|amends| BIP044
    BIP053 -.->|amends| BIP052
    BIP055 -.->|amends| BIP006
    BIP055 -.->|amends| BIP018
    BIP055 -.->|amends| BIP035
    BIP055 -.->|amends| BIP041
    BIP056 -.->|amends| BIP002
    BIP056 -.->|amends| BIP038
    BIP056 -.->|amends| BIP051

    %% Depends on (transitively reduced)
    BIP002 --> BIP001
    BIP003 --> BIP002
    BIP004 --> BIP003
    BIP005 --> BIP003
    BIP006 --> BIP005
    BIP007 --> BIP008
    BIP009 --> BIP004
    BIP009 --> BIP006
    BIP009 --> BIP008
    BIP010 --> BIP007
    BIP010 --> BIP009
    BIP011 --> BIP010
    BIP012 --> BIP011
    BIP013 --> BIP016
    BIP014 --> BIP013
    BIP014 --> BIP017
    BIP015 --> BIP036
    BIP015 --> BIP053
    BIP016 --> BIP012
    BIP018 --> BIP042
    BIP019 --> BIP014
    BIP020 --> BIP019
    BIP021 --> BIP022
    BIP022 --> BIP012
    BIP023 --> BIP022
    BIP024 --> BIP021
    BIP025 --> BIP023
    BIP025 --> BIP029
    BIP025 --> BIP030
    BIP026 --> BIP015
    BIP027 --> BIP021
    BIP028 --> BIP024
    BIP028 --> BIP027
    BIP029 --> BIP028
    BIP030 --> BIP021
    BIP031 --> BIP025
    BIP032 --> BIP039
    BIP033 --> BIP020
    BIP033 --> BIP036
    BIP033 --> BIP047
    BIP034 --> BIP014
    BIP035 --> BIP041
    BIP035 --> BIP048
    BIP035 --> BIP051
    BIP036 --> BIP025
    BIP036 --> BIP034
    BIP037 --> BIP025
    BIP038 --> BIP031
    BIP038 --> BIP034
    BIP039 --> BIP037
    BIP039 --> BIP038
    BIP040 --> BIP039
    BIP041 --> BIP032
    BIP042 --> BIP039
    BIP043 --> BIP018
    BIP043 --> BIP051
    BIP043 --> BIP053
    BIP044 --> BIP040
    BIP045 --> BIP047
    BIP046 --> BIP047
    BIP046 --> BIP052
    BIP047 --> BIP042
    BIP047 --> BIP044
    BIP048 --> BIP042
    BIP049 --> BIP040
    BIP049 --> BIP041
    BIP050 --> BIP047
    BIP050 --> BIP051
    BIP050 --> BIP053
    BIP054 --> BIP052
    BIP054 --> BIP053
    BIP051 --> BIP047
    BIP052 --> BIP032
    BIP052 --> BIP044
    BIP055 --> BIP051
    BIP056 --> BIP047
    BIP056 --> BIP052

    %% Status color classes
    classDef implemented fill:#d4edda,stroke:#2e7d32,stroke-width:1.5px,color:#1b4332
    classDef partial fill:#fff3cd,stroke:#c69500,stroke-width:1.5px,color:#533f03
    classDef decided fill:#f8d7da,stroke:#c62828,stroke-width:1.5px,color:#6b111a
    classDef draft fill:#fdecef,stroke:#c62828,stroke-width:1.5px,stroke-dasharray:5 3,color:#6b111a
    classDef obsolete fill:#e2e3e5,stroke:#6c757d,stroke-width:1.5px,color:#383d41
    classDef reference fill:#d6e9f8,stroke:#1565c0,stroke-width:1.5px,color:#0d3c61
    class BIP001,BIP002,BIP004,BIP005,BIP006,BIP007,BIP008,BIP009,BIP010,BIP011,BIP012,BIP013,BIP014,BIP016,BIP017,BIP019,BIP020,BIP021,BIP022,BIP023,BIP024,BIP025,BIP027,BIP028,BIP029,BIP030,BIP031,BIP034,BIP037,BIP038,BIP039,BIP040,BIP042,BIP048,BIP051,BIP052 implemented
    class BIP026,BIP032,BIP035,BIP036,BIP041,BIP047 partial
    class BIP018,BIP033,BIP055,BIP056 decided
    class BIP015,BIP043,BIP046,BIP049,BIP050,BIP053,BIP054 draft
    class BIP003 obsolete
    class BIP044,BIP045 reference

    %% Clickable links
    click BIP001 "bip001_bytecode-compiler.md"
    click BIP002 "bip002_object-model.md"
    click BIP003 "bip003_type-system.md"
    click BIP004 "bip004_repl.md"
    click BIP005 "bip005_modules.md"
    click BIP006 "bip006_module-sources-and-aot.md"
    click BIP007 "bip007_effects.md"
    click BIP008 "bip008_static-typing.md"
    click BIP009 "bip009_test-coverage.md"
    click BIP010 "bip010_type-checker-simplification.md"
    click BIP011 "bip011_core-types.md"
    click BIP012 "bip012_grammar-improvements.md"
    click BIP013 "bip013_iterators.md"
    click BIP014 "bip014_optimization-passes.md"
    click BIP015 "bip015_ast-in-the-front-end.md"
    click BIP016 "bip016_consolidating-effect-annotations.md"
    click BIP017 "bip017_higher-order-function-effects.md"
    click BIP018 "bip018_tracking-java-improvements.md"
    click BIP019 "bip019_refactoring-axioms.md"
    click BIP020 "bip020_array-types.md"
    click BIP021 "bip021_optional-variadic-overloaded-arguments.md"
    click BIP022 "bip022_intersection-types.md"
    click BIP023 "bip023_type-aliases.md"
    click BIP024 "bip024_tail-calls.md"
    click BIP025 "bip025_compile-to-wasm.md"
    click BIP026 "bip026_multiline-strings-and-string-templates.md"
    click BIP027 "bip027_tackling-complexity-in-the-compiler.md"
    click BIP028 "bip028_exception-handling.md"
    click BIP029 "bip029_batest-v2-and-ir-goldens.md"
    click BIP030 "bip030_axiom-nullability-and-inferred-effects.md"
    click BIP031 "bip031_ranges.md"
    click BIP032 "bip032_the-great-escape.md"
    click BIP033 "bip033_tensors.md"
    click BIP034 "bip034_immutable-def-and-mutable-var.md"
    click BIP035 "bip035_babblebabble.md"
    click BIP036 "bip036_compiler-simplification-and-god-class-splits.md"
    click BIP037 "bip037_babble-test-hygiene.md"
    click BIP038 "bip038_pattern-matching.md"
    click BIP039 "bip039_mir-deorbitation.md"
    click BIP040 "bip040_constructors.md"
    click BIP041 "bip041_crib-server.md"
    click BIP042 "bip042_egraph-pipeline-rewrites.md"
    click BIP043 "bip043_parallelism.md"
    click BIP044 "bip044_babble-hierarchies.md"
    click BIP045 "bip045_the-optimization-zoo.md"
    click BIP046 "bip046_formal-verification-strategies.md"
    click BIP047 "bip047_scalar-bounds.md"
    click BIP048 "bip048_literally-optimization-guard.md"
    click BIP049 "bip049_debug-info-stack-traces-and-diagnostics.md"
    click BIP050 "bip050_compiling-to-native.md"
    click BIP051 "bip051_standard-library.md"
    click BIP052 "bip052_unified-call-contract-and-effect-checker.md"
    click BIP053 "bip053_unified-capabilities-alias-heap-and-typed-tree.md"
    click BIP054 "bip054_java-interop-on-a-sound-core.md"
    click BIP055 "bip055_multi-module-maven-and-babble-plugin.md"
    click BIP056 "bip056_enums.md"
```

## Milestones done

Each milestone was verified in every execution mode of its time, with a byte-identical render of `examples/raytracer/assets/scene.ppm` (originally `examples/raytracer-argon/scene.ppm` before the ray-tracer unification).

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

Expression-oriented `match x case <pattern> [if <guard>] then (...) else (...)` (`BIP038-I1`–`I6`), with the `x in c` / `x not in c` membership operators, across `Babble.g4` (pure `SLL`), `Formatter`, `BabbleSession.classify`, `MatchTyper` + AST-free Maranget `MatchExhaustiveness` (`bool`, `T?`, unions, Java `enum`/`sealed`, nested records, `list`/`array` lengths, counterexample witnesses, reachability, redundant `else` warning), `EffectBodyWalker` (`@BORROWED`/`@UNIQUE`/`frozen`/`nothrow`) & `SizeChangeTermination` structural descent through record destructuring, `Interpreter`, `HirExpr.Match` / `HirPattern`, JVM `MatchEmitter` (`TABLESWITCH`/`LOOKUPSWITCH`/string hash-switch/AOT enum switch-map), `-O1` constant folding & `ScalarReplacePass` SROA on `match RecordNew(...)`, `-O2` constant-branch folding (originally `MirTerminator.Switch` + `SccpPass`, later unified onto `HirSccpPass` by `BIP039`), and WebAssembly 3.0 `WasmMatchEmitter` (`br_table`, `ref.test`, `struct.get`).

- Spans: `BIP038`, `BIP002`, `BIP008`, `BIP012`, `BIP013`, `BIP014`, `BIP016`, `BIP019`, `BIP024`, `BIP025`, `BIP027`, `BIP029`, `BIP031`, `BIP034`, `BIP037`

#### RM015 — E-graph pipeline & algebraic loop rewrites (`BIP042`)

Completed `BIP014-I5` Half B (`O12`) independently of a standard library via [BIP042](bip042_egraph-pipeline-rewrites.md) (`BIP042-I1`–`I4`): shared `EGraph` `injective`/`monotone` algebraic comparison rules (`-O1`/`-O2` + `AlgebraicVerifier`), dominator-scoped cross-statement `UnaryCallOrigin` cancellation in `HirAeGraphPass`, Java `axiom` algebraic trait propagation in `EffectChecker.recordAllCallEffects`, the 11-op `PIPE_*` E-node dialect, monotonic selectivity-weighted `PipelineRules.costModel()`, declarative `PipelineRules` (`R1`–`R8`), and `PipelineRewritePass` (`HirPipelineLifter`, `HirPipelineAnalysis`, `HirPipelineLowerer`) at `-O2` across both JVM bytecode and WebAssembly 3.0 (6.0× faster than `-O1` and 11.4× faster than `-O0` on the fused `pipeline` benchmark, zero intermediate `ArrayList` allocations), unlocking `BIP018-P1` (`RM016`).

- Spans: `BIP042`, `BIP014`, `BIP007`, `BIP011`, `BIP013`, `BIP016`, `BIP017`, `BIP025`, `BIP027`, `BIP029`, `BIP031`, `BIP034`, `BIP039`

#### RM032 — Unified `CallContract` & formal effect-checker architecture (`BIP052`)

Landed `BIP036-I1` (`FileFacts`, `TypingPass`, `TypingResults`, `DiagnosticSink`, single-source `SlotInference`, retiring `TypeChecker.resetPass()`) and rebuilt Babble's intra-procedural effect and ownership checker via [BIP052](bip052_unified-call-contract-and-effect-checker.md) (`BIP052-I1`–`I6`): AST-free, reflection-free `CallContract` semilattice (`SlotMode` adopted across `CallableSummary`/`JavaCallProfile`, `ReturnRecipe`, `CallbackClause`, `CallContract.join`, `CallContract.unknown`), single 8-step `CallTransfer.apply(...)` + `CallbackTransfer`, `CallTargetResolver` + `JavaCallLowering` + `CollectionEffectAnalyzer` + `EffectCallGraph`, lifetime-separated `EffectFlowState` + `EffectEscapeRules` (deleting `CallEffectAnalyzer`, `JavaCallResultOrigins`, `StoredValueEscapes`, and `BranchValueJoins` and isolating `java.lang.reflect.*` out of `EffectBodyWalker`), first-class `CaptureInfo` (`List<CapturedSlot>` with `(mut, shallow)`-bucketed `widen`) on `Reachability.Origin` (retiring `boundMethodReceivers` and enforcing `mut` on bound `mut` method selection), `SymbolicEffectSummary` + `TypedModuleSummary` `CallbackReturnSink[]`, `curated.ba` Java SAM `calling`/`storesCallback` axioms, and Tier 3 property tests (`CallTransferPropertyTestCase`, `EffectLatticePropertyTestCase`) verifying Soundness Laws L1–L8 directly on Java lattice values.

- Spans: `BIP052`, `BIP007`, `BIP016`, `BIP017`, `BIP019`, `BIP027`, `BIP028`, `BIP032`, `BIP034`, `BIP036`, `BIP038`, `BIP040`, `BIP044`, `BIP046`

#### RM031 — Standard library (`std/...`) & `babble.path` (`BIP051`)

Delivered [BIP051](bip051_standard-library.md) (`BIP051-D1`–`D25` settled; `BIP051-I0`–`I6`): native C/Java bitwise operators (`~`, `<<`, `>>`, `>>>`, `&`, `^`, `|`, and compound assignments) with class operator methods, contextual `io` keyword, static compile-time target-overlay resolution (`*.jvm.ba`/`*.wasm-js.ba`/`*.wasm.ba`/…), `babble.path` (`-I`) override precedence & user `.ba` fallback (`StdModuleSource`, `--no-std-override`, `babblec` AOT bundling), and Babble's strictly acyclic 4-layer standard library (`std/atoms` auto-imported prelude, `std/math` bit-exact `fdlibm`, `std/text`, `std/func` with `BIP042` `-O2` pipeline fusion, `std/collections` with acyclic pure-Babble portable structures, `std/sys` with `Rng`/`Lcg32`, `std/time`, `std/io`, `std/net`, and `std/ffi`), migrating `examples/raytracer` directly to `std/math` and `std/sys.Lcg32`, verified across all JVM modes and WebAssembly 3.0 with `StdContractTestCase` and a report-only `Stdlib (std/**/*.ba)` JaCoCo coverage scope.

- Spans: `BIP051`, `BIP005`, `BIP006`, `BIP007`, `BIP011`, `BIP013`, `BIP016`, `BIP017`, `BIP018`, `BIP019`, `BIP020`, `BIP021`, `BIP025`, `BIP028`, `BIP031`, `BIP034`, `BIP038`, `BIP040`, `BIP042`, `BIP043`, `BIP047`, `BIP049`, `BIP050`

#### RM026 — `literally` optimization guard & `forever (...)` alignment (`BIP048`)

Delivered [BIP048](bip048_literally-optimization-guard.md) (`BIP048-D1`–`D10` settled; `BIP048-I1`–`I4`): the expression-level `literally ( ... )` optimization barrier (`LITERALLY NL* block`, pure `SLL`, `literally` in `memberName`) and `forever ( ... )` (`FOREVER NL* block`, `BIP048-D10`), transparent to types, effects and scoping; `HirExpr.Literally` keeps its body's exact `-O0` HIR under `-O1`/`-O2` and is an opaque value outside (never folded, CSE'd, hoisted or dropped, no bounds out, outer variables it touches forgotten or escaping), prints as `(literally ...)` in `hir` goldens, and costs nothing at run time in the interpreter, JVM bytecode and WebAssembly 3.0. Specs in `control/literally.batest.md` (with the `BIP032` adversarial trials) and `compiler/literally_barrier.batest.md`.

- Spans: `BIP048`, `BIP012`, `BIP014`, `BIP016`, `BIP024`, `BIP025`, `BIP029`, `BIP039`, `BIP042`, `BIP045`, `BIP047`

## Roadmap

The milestones below sequence all remaining planned BIP work: `BIP015-Q1`/`Q3`–`Q8`, `BIP018-P0`–`P4`, `BIP026-P2`–`P5`, `BIP032-P1`–`P4`, `BIP033-P1`–`P6`, `BIP035-P6` (optional), `BIP036-P5`–`P6`/`P8`–`P9`, `BIP041-P6`, `BIP043-Q1`–`Q6` / `BIP043-P1`–`P6`, `BIP046-Q1`–`Q6` / `BIP046-P1`–`P4`, `BIP047-P6`–`P7`, `BIP049-Q1`–`Q5` / `BIP049-P1`–`P6`, `BIP050-Q1`–`Q7` / `BIP050-P1`–`P5`, `BIP053-P2`–`P3`, `BIP054-Q1`–`Q8` / `BIP054-P1`–`P4`, and `BIP055-P1`–`P5`. Work that no BIP specifies yet is in the [backlog](#backlog-awaiting-a-bip); a milestone that needs one of those items starts by writing its BIP.

Every milestone ends with `mvn -B package -PO2` green in all execution modes (`interpret`, `-O0`, `-O1`, `-O2`, `wasm-js -O1`/`-O2`), `ParserGrammarTestCase`, `RuntimeBoundaryTestCase`, `ArchitectureBoundaryTestCase`, `AxiomsTestCase`, `-format -check`, the `-Pbatest` coverage gate, and a byte-identical render of `examples/raytracer/assets/scene.ppm`. The exit criteria below list only what each milestone adds.

The order follows constraints recorded in the BIPs:

- **Simplify before large front-end work.** `BIP036` (`RM020`) has already cleared every `> 2,000`-LOC grandfathered monolith (`GRANDFATHERED_CEILINGS` empty); finishing `TypeChecker.resetPass()` retirement, the remaining effect/`WasmObjectSystem`/`AxiomData` splits, and the `<= 1,500`-line ceiling gives `BIP015` Option 2, `BIP033`, and `BIP047` Layer 2 clean seams.
- **Harden soundness early.** `BIP032` (`RM021`) has already locked 23 red-team/remediation rounds into `src/test/batest/soundness/` via `-crib` (`BIP041-I1`–`I5`), and `BIP053` (`RM033`) directly addresses the three core fault lines Round 22 exposed after `RM032` (`BIP052`): landing `RM033` ahead of `RM014` (`BIP015`) and `RM017` (`BIP043`) takes the AST out of all five front-end analyzers plus `HirBuilder` (`BIP053-I1`) and retires `frozen` in favor of a 2×3 capability grid (`BIP053-P3`) that simplifies `Send`/`Sync` and Perceus RC (`RM029`). `BIP054` (`RM034`) then rebuilds Java interop on that core, unverified by default; its first phase (`BIP054-P1`, including `BIP036-P9`'s `AxiomData` split) can land at any time. Completing `RM021`'s Tier 3 property suites, automated `-Pescape` fuzzer, and `BIP041-P6` exact branch credit reinforces that foundation.
- **Safety nets and formal verification at any time.** The JDK 25 and 27 CI legs (`BIP018-P0`, `RM025`, exempt from `BIP018-D4`), a thread-safe `Interpreter` (`BIP043-P1`), and `BIP046` (`RM028`, formal verification of `BIP044` lattices and `AlgebraicRules`/`PipelineRules`/`IntBounds` rules) depend on nothing; `BIP046-P4` (Data-Race Freedom & TLA+ protocol model checking) is specifically designed to precede `RM017` (`BIP043`) implementation.
- **`BIP014` is complete (`RM015`), unblocking `BIP018-P1` (`RM016`).** [BIP042](bip042_egraph-pipeline-rewrites.md) completed `BIP014-I5` Half B (`O12`) independently of a standard library, and [BIP039](bip039_mir-deorbitation.md) unified `-O2` onto `HIR` so `BIP018-P2` only ports one emitter (`HirEmitter`) to the Class-File API; `std/...` and `babble.path` (`BIP005-D5`) landed in [BIP051](bip051_standard-library.md) (`RM031`), unblocking `std/parallel` (`RM017`), generalizing `std/foreign` into `std/ffi/c` (`RM016`), and supplying shared pure-Babble core collections and Perceus/no-GC runtime hooks for `RM029` (`BIP050`). [BIP055](bip055_multi-module-maven-and-babble-plugin.md) (`RM035`) replaces `BIP018-P1`'s draft module split with the full 8-module Maven reactor and `babble-maven-plugin`, ready at any time ahead of `RM016`.
- **Choose the parser before string templates.** `BIP026-P2` splits `Babble.g4` into lexer modes, so `BIP015` is settled first (`RM014`). Neither is on the critical path to `BIP018`.
- **Bounded scalar types, tensors, and `babblebabble` are independent.** `BIP047` Layer 2 (`RM027`, built on shipped Layer 1 `BIP047-I1`–`I5`) and `BIP033` (`RM023`, tensors) are pure-`SLL` front-end additions independent of `BIP015` and `BIP018` (`RM020` recommended ahead of both; `RM027` complements `RM023` dim positivity and `RM028` SMT verification); `BIP035` (`RM022`) builds on `BIP025` Wasm and `BIP034`–`BIP040` as an independent differential oracle and symbolic benchmark.

| Milestone |                                 Slice                                  |                                                                             Remaining BIP work                                                                              |                            Prerequisites                            |                                                                                                                                  Notes                                                                                                                                   |
|-----------|------------------------------------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------|---------------------------------------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **RM014** | Front-end decision & string templates                                  | `BIP015-Q1`, `Q3`–`Q8` (and the migration it picks); `BIP026-Q4`–`Q10` → `BIP026-P2`–`P5`                                                                                   | `RM012` (`RM020` & `RM026` recommended ahead of `BIP015` migration) | A parser migration, if chosen, lands before `BIP026-P2`.                                                                                                                                                                                                                 |
| **RM016** | `Babble 21` & `Babble 25` editions                                     | `BIP018-P1`–`P2`                                                                                                                                                            | `RM025` (`RM015` landed; `RM035` supersedes `BIP018-P1`'s split)    | Unblocked by `RM015` (`BIP014` complete, `BIP018-D4`); `BIP039` narrowed `P2` to `HirEmitter` alone.                                                                                                                                                                     |
| **RM017** | Verified parallelism, `Babble 28` & Valhalla                           | `BIP018-P3`–`P4`, `BIP043-Q1`–`Q6` → `BIP043-P1`–`P6` (`BIP007` §10)                                                                                                        | `RM016` (`RM031` landed; `RM028` `BIP046-P4` optional precursor)    | `BIP043-P1` (thread-safe `Interpreter`) can land any time before.                                                                                                                                                                                                        |
| **RM020** | Compiler simplification & god-class splits                             | `BIP036-P5` wiring, `P6` (`EffectAstExtractors`), `P8` (`WasmObjectSystem`), `P9` (`I1`/`I3`/`I7`, `BIP052` effect split, & Wasm/lowering splits landed; `P2`/`P4` retired) | `RM013`, `RM018`                                                    | `0` >2,000-LOC exemptions left; shrinks the blast radius of `RM014` (`BIP015` Option 2), `RM023`, and `RM027`.                                                                                                                                                           |
| **RM021** | Adversarial soundness (*The Great Escape*) & `-crib` branch credit     | `BIP032-P1` (Tier 3 property suites), `BIP032-P2`–`P4`; `BIP041-P6`                                                                                                         | `RM013`, `RM018`                                                    | Actively underway (`BIP041-I1`–`I5` & 23 red-team rounds landed); hardens soundness ahead of `RM017`.                                                                                                                                                                    |
| **RM022** | `babblebabble` pure-Babble interpreter                                 | `BIP035-P6` *(optional; `BIP035-I1`–`I5` landed)*                                                                                                                           | `RM018`                                                             | Core interpreter, raytracer parity, Level-2 meta-circular self-hosting, and Wasm 3.0 playground landed; only optional `BIP035-P6` self-hosted static type checker remains.                                                                                               |
| **RM023** | Tensors with dimensional safety                                        | `BIP033-P1`–`P6`                                                                                                                                                            | `RM013`, `RM018`                                                    | Independent of `BIP015` and `BIP018` (`RM020` recommended ahead of large front-end additions).                                                                                                                                                                           |
| **RM025** | JDK 25 & 27 CI legs                                                    | `BIP018-P0`                                                                                                                                                                 | —                                                                   | Any time (exempt from `BIP018-D4`).                                                                                                                                                                                                                                      |
| **RM027** | Bounded scalar types (`BIP047` Layer 2)                                | `BIP047-P6`–`P7`                                                                                                                                                            | — (Layer 1 `BIP047-I1`–`I5` landed)                                 | Decided, optional follow-up (`RM020` recommended ahead of front-end type-checker additions).                                                                                                                                                                             |
| **RM028** | Formal verification                                                    | `BIP046-Q1`–`Q6` → `BIP046-P1`–`P4`                                                                                                                                         | —                                                                   | Draft; independent parallel track (`BIP046-P4` designed to precede `RM017` `BIP043` implementation).                                                                                                                                                                     |
| **RM029** | Native compilation (LLVM IR, Perceus RC & tiny-footprint targets)      | `BIP050-Q1`–`Q7` → `BIP050-P1`–`P5`                                                                                                                                         | `RM018`                                                             | Draft; builds on `BIP025` Portable Core, `BIP039` unified HIR, `BIP044` ownership/effects, and `BIP047` bounds; independent of `BIP015` and `BIP018`.                                                                                                                    |
| **RM030** | Stack traces, debug info, rich diagnostics & deterministic obfuscation | `BIP049-Q1`–`Q5` → `BIP049-P1`–`P6` (`BIP049-D1`–`D10` settled)                                                                                                             | —                                                                   | Independent across `Interpreter`, JVM, `babblec`, and Wasm 3.0; `BIP049-P1`–`P4` ready now, `P5`–`P6` stretch production obfuscation + `-deobfuscate`.                                                                                                                   |
| **RM033** | Sound core: 2×3 capabilities, `AliasHeap` & `TypedTree`                | `BIP053-I1`, `BIP053-P2`–`P3` (`BIP053-D1`–`D5`, `D10`–`D11` awaiting review; `BIP053-I1` landed)                                                                           | `RM032` (`BIP052` & PR #277 landed)                                 | Draft; recommended ahead of `RM014` (`BIP015`; takes the AST out of all 5 analyzers and `HirBuilder`), `RM017` (`BIP043`, simplifies `Send`/`Sync` by retiring `frozen`), `RM029` (`BIP050`, preserves `const unique` for Perceus reuse), and `RM034` (`BIP054`).        |
| **RM034** | Java interop on the sound core                                         | `BIP054-Q1`–`Q8` → `BIP054-P1`–`P4`                                                                                                                                         | `RM033` (except `BIP054-P1`, which can land any time)               | Draft; `BIP054-P1` (declarative JDK axioms, `AxiomData` split) is independent; top-by-default (`BIP054-P3`) needs `RM033`'s capabilities.                                                                                                                                |
| **RM035** | Multi-module Maven split & `babble-maven-plugin`                       | `BIP055-P1`–`P5` (`BIP055-D1`–`D9` settled)                                                                                                                                 | —                                                                   | Decided, ready now; delivers the 8-module reactor, `ServiceLoader` backend SPIs, `babble-runtime` JPMS `module-info.java`, standalone `babble-crib`, `javac`-style `babble-maven-plugin`, and standalone `examples/raytracer/pom.xml` + `examples/babblebabble/pom.xml`. |

### RM014 — Front-end decision & string templates

Settle [BIP015](bip015_ast-in-the-front-end.md) before the lexer-mode split, then build string templates on the chosen front end.

- **Spans:** `BIP015`, `BIP026`, `BIP012`, `BIP014`, `BIP016`, `BIP017`, `BIP019`, `BIP029`
- **Decision first:** settle `BIP015-Q1`, `Q3`–`Q8` (`BIP015-Q2` is moot after `BIP014`/`BIP039` completed): keep ANTLR4, put a Babble-owned AST behind it (building on `RM020`'s `BIP036` seams), or replace it (with `RM022` `babblebabble` as a pathfinder for Option 6). A migration, if chosen, lands first, with identical parses and `BabbleSession.classify` results on every source (including `BIP031` ranges, `BIP038` `match`/`in`, `BIP040` `init`, and `RM026` `literally`/`forever (...)` if landed), so `BIP026-P2` is written once.
- **Deliverables:**
  - `BIP026-P2`: template syntax (`t"..."`, `t"""..."""`, `rt"..."`, `t$$"""..."""`, `$(expr)`) through lexer modes, with formatter and `classify` support.
  - `BIP026-P3`–`P4`: `java.base`-only `Template` and `Placeholder` with lazy memoization, `template`/`placeholder` core types, evaluation policies (`tmpl.eval(policy)`) and effect tracking.
  - `BIP026-P5`: constant folding and `StringConcatFactory` lowering of direct `.render()` calls at `-O1`.
- **Exit criteria:** template specifications and effect tests, no `Template` allocation on a direct `.render()`, and the coverage gate extended to the parser if ANTLR4 goes (`BIP015-Q8`).

### RM016 — `Babble 21` & `Babble 25` editions

Continue [BIP018](bip018_tracking-java-improvements.md) now that `BIP014` is complete: the module split, and a `Babble 25` edition without ASM.

- **Spans:** `BIP018`, `BIP006`, `BIP014`, `BIP019`, `BIP025`, `BIP034`, `BIP039`, `BIP040`
- **Depends on:** `RM025` (the CI legs); `RM015` (`BIP014` complete, `BIP018-D4`) has landed.
- **Deliverables:**
  - `BIP018-P1`: the `babble-runtime` / `babble-core` (including `org.babblelang.wasm`) / `babble-backend-asm` / `babble-21` split behind SPIs, with no change in behavior, and `babblec -target N` reconciled with `BIP025`'s `-target jvm|wasm-js|wasm-bare`.
  - `BIP018-P2`: a Class-File API backend (porting only unified `HirEmitter`, since `BIP039` retired `MirEmitter`), `ScopedValue`, `lazy def`, `scoped def` (including WebAssembly 3.0 lowering), target-gated `std/ffi/c` (generalizing `std/foreign` per `BIP051-D12`), and JEP 500 trusted-final `ACC_FINAL` on immutable fields (building on `BIP034-I5` and `BIP040-I3`).
- **Exit criteria:** identical results across `interpret`, `babble-21`, `babble-25`, `babble-25 -target 21`, and WebAssembly 3.0, and a boundary test per module.

### RM017 — Verified parallelism, `Babble 28` & Valhalla

Deliver [BIP043](bip043_parallelism.md) (making Babble safe on several threads in both backends with verified `Send`/`Sync`/`threadsafe` checks, `parallel (...)` fork-join, and `std/parallel` combinators), and back it with structured concurrency and value classes on newer JDKs.

- **Spans:** `BIP043`, `BIP007`, `BIP018`, `BIP002`, `BIP011`, `BIP016`, `BIP017`, `BIP020`, `BIP021`, `BIP022`, `BIP025`, `BIP042`, `BIP046`
- **Depends on:** `RM016` (`RM031` `BIP051-I1`/`BIP051-I3` landed). `BIP043-P1` (thread-safe `Interpreter`) is independent; `RM028` (`BIP046-P4`, pre-implementation Data-Race Freedom & TLA+ protocol verification) is an optional precursor.
- **Deliverables:**
  - `BIP043-P1`: A thread-safe `Interpreter` (no mutable current-scope field, audited runtime caches), so multi-threaded `examples/raytracer/raytracer_jvm.ba` renders run interpreted.
  - `BIP043-P2`–`P6`: Settle `BIP043-Q1`–`Q6` and deliver auto-derived `Send`/`Sync` marker interfaces, pure-by-default `threadsafe` inference, scoped `unique` borrowing & disjoint in-place parallel mutation, `parallel (def ... ) [then (...)]`, portable `std/parallel` combinators (`map`, `filter`, `reduce`, `forEach`, `fill`, `mapInPlace`, `forEachMut`), and `examples/raytracer` migration.
  - `BIP018-P3`: `StructuredTaskScope`-backed combinators and `babble-28`.
  - `BIP018-P4`: `babble-28-preview` with `record`s as value classes (`JEP 401`, extending `java.lang.Object` directly per `BIP020-D18`) and `JEP 539` `ACC_STRICT_INIT | ACC_FINAL` on immutable `def` fields.
- **Exit criteria:** multi-threaded differential tests, race-freedom checks on `parallel (...)` and the combinators, Wasm 3.0 sequential portability parity, and Argon allocation and throughput benchmarks on each edition.

### RM020 — Compiler simplification & god-class splits

Deliver [BIP036](bip036_compiler-simplification-and-god-class-splits.md) with zero behavioral change, dismantling every remaining compiler god class and tightening the repository-wide file ceiling from `<= 2,000` (now with zero grandfathered exemptions) to `<= 1,500` lines ahead of `BIP015` Option 2, `BIP033`, and `BIP047` Layer 2.

- **Spans:** `BIP036`, `BIP010`, `BIP014`, `BIP015`, `BIP019`, `BIP025`, `BIP027`, `BIP039`
- **Depends on:** `RM013`, `RM018`.
- **Deliverables:**
  - *Already landed:* `BIP036-I3` (`HirBuilder`), `BIP036-I7` (`HirEmitter` & `CallEmitter`), `BIP036-P5` (`LoweringAnalyzer`/`DispatchTargetDeriver` split), `BIP036-P8` (`WasmFuncEmitter`, `WasmRuntimeGen`, `WasmCoreEmitter`, `WasmCallEmitter` splits), `BIP036-P9` (`ScalarReplacePass` split and draining `GRANDFATHERED_CEILINGS` to `Map.of()`), and `BIP036-P2`/`P4` retired by `BIP039`.
  - `BIP036-I1` & `BIP036-P5` wiring: lifetime-separated `TypeChecker` data model (`FileFacts`, single-source `SlotInference`, fresh-per-walk `TypingPass`, `TypingResults`, `DiagnosticSink`) retiring `TypeChecker.resetPass()` (collaborators `ExpressionTyper`, `ExceptionTyper`, `CallableTyper`, `TypeCheckDiagnostics` already landed), then switching `LoweringAnalyzer`/`DispatchTargetDeriver` to `TypingResults`.
  - `BIP036-P6`: pure structural splits of `EffectBodyWalker`, `CallEffectAnalyzer`, and `EffectAstExtractors` (`EffectFlowState`, `EffectEscapeTracker`, `JavaCallEffectAnalyzer`, `AlgebraicAstExtractor`, `ScpAstExtractor`) with zero `java.lang.reflect.*` in `EffectBodyWalker`.
  - `BIP036-P8`–`P9`: remaining `WasmObjectSystem` split (`WasmDispatchTableGen`), `AxiomParser`/`AxiomData` AST isolation, trimming remaining `1,500–2,000`-LOC files, and tightening `ArchitectureBoundaryTestCase.HARD_MAX_LOC` to `<= 1,500` lines.
- **Exit criteria:** `ArchitectureBoundaryTestCase` enforcing `<= 1,500` LOC on every `.java` file in `src/main/java`, `AxiomData` in `AST_FREE_ANALYSIS_CORES`, and `effectCheckerIsolatesReflection` covering `EffectBodyWalker`, with zero semantic regressions.

### RM021 — Adversarial soundness (*The Great Escape*) & `-crib` branch credit

Deliver [BIP032](bip032_the-great-escape.md) and finish [BIP041](bip041_crib-server.md) (`-crib`), turning ad-hoc bug hunting into a permanent adversarial defense layer across types, effects, ownership, optimizer/Wasm parity, Java axioms and algebraic/termination verifiers.

- **Spans:** `BIP032`, `BIP041`, `BIP007`, `BIP008`, `BIP014`, `BIP016`, `BIP017`, `BIP019`, `BIP025`, `BIP027`, `BIP028`, `BIP029`, `BIP030`, `BIP034`, `BIP038`, `BIP039`, `BIP047`
- **Depends on:** `RM013`, `RM018`. Independent of `RM014` and `RM020`; can run in parallel.
- **Deliverables:**
  - *Already landed:* `BIP041-I1`–`I5` (`-crib` loopback HTTP server with warm, poison-audited, killable worker JVM pool, automatic parity diffing, optional `wasm-O1`/`wasm-O2`, and JDWP fast coverage probes); `BIP032-P1` quarantine plumbing (`src/test/batest/jailbreaks/` excluded from all 4 CI runners) and 23 red-team/remediation rounds locked into 16 `src/test/batest/soundness/` suites (`1` open jailbreak, a tracked design trade-off).
  - `BIP041-P6`: exact branch credit in `-crib` coverage probes from suite JaCoCo baselines.
  - `BIP032-P1` *(remaining)*: package-private Tier 3 white-box property suites (`TypeAlgebraPropertyTestCase`, `EffectLatticePropertyTestCase`, `AxiomSoundnessTestCase`).
  - `BIP032-P2`–`P3`: Tier 1 runtime canary oracles, parallel-safe Tier 2 multi-mode differential/verifier oracle (reusing `BIP041-I1`'s `BabbleCompiler.resolveVerify(engine)` and `org.babblelang.batest`), layered combinatorial-matrix + AST + corpus/EMI generators, parse-tree-guided `.batest.md`-emitting delta-minimizer, `<= 5s` `EscapeSmokeTestCase`, and opt-in `-Pescape` soak profile.
  - `BIP032-P4`: deep `-Pescape` soak campaigns across all 6 surfaces (including `BIP034`–`BIP047` and portable Wasm parity) and full remediation of confirmed escapes (`BIP032-D7`).
- **Exit criteria:** `EscapeSmokeTestCase` (`<= 5s` deterministic single-leg smoke in `mvn test`), Tier 3 white-box property suites green, `0` untriaged `S0`/`S1` escapes from `-Pescape` soak, and every confirmed escape locked in `src/test/batest/soundness/*.batest.md`.

### RM022 — `babblebabble` pure-Babble interpreter

Delivered [BIP035](bip035_babblebabble.md) (`BIP035-D1`–`D12` settled; `BIP035-I1`–`I5` landed; optional `BIP035-P6` remaining): a first-class 100% portable pure-Babble interpreter under `src/main/babble/babblebabble/` serving as a symbolic compiler stress test, independent differential oracle, and zero-backend browser WebAssembly playground.

- **Spans:** `BIP035`, `BIP012`, `BIP013`, `BIP015`, `BIP020`, `BIP021`, `BIP024`, `BIP025`, `BIP026`, `BIP028`, `BIP029`, `BIP031`, `BIP034`, `BIP038`, `BIP040`, `BIP041`, `BIP047`, `BIP048`, `BIP051`
- **Depends on:** `RM018` (`BIP025` Wasm portability & backend) and `RM031` (`BIP051` `std/...`). Independent of `RM014` and `RM016`.
- **Deliverables:**
  - *Already landed:* `BIP035-I1`–`I5`: 19 `WASM_BARE`-clean core modules (`10,894` LOC, dogfooding `std/text`) + 3 thin host wrappers (`jvm_bridge.ba`, `jvm_cli.ba`, `wasm_playground.ba`), `org.babblelang.babblebabble` host adapter (`Mode.BABBLEBABBLE`, opt-in `CribMode.BABBLEBABBLE`, `-Pbabblebabble` profile, keeping `babble-runtime.jar` and `-Pbatest` scopes untouched), 100% parse parity vs ANTLR4, 0 divergences across all portable `.batest.md` specs, `examples/raytracer/selftest.ba` & byte-identical `raytracer_ppm.ba` PPM output, meta-circular Level-2 "`babblebabblebabble`" self-hosting, `Benchmarks` `-O0`/`-O1`/`-O2` rows, and `babblec -target wasm-js` `-O1`/`-O2` playground compilation (`examples/babblebabble/playground.html` served via `-dev-server`).
  - `BIP035-P6` *(optional)*: self-hosted `BIP044` Hierarchy 1 static type checker (`typechecker.ba`).
- **Exit criteria:** `BabbleBabblePortabilityTestCase` (0 `java.*` imports, `WasmPortabilityChecker` `WASM_BARE` clean on `api.ba`), 100% parse parity across all `.ba` and `.batest.md` sources, `0` divergences on portable specs, byte-identical `examples/raytracer/raytracer_ppm.ba` PPM output via `babblebabble`, and verified meta-circular & Wasm `-O1`/`-O2` playground runs (all green for `BIP035-I1`–`I5`; `BIP035-P6` adds standalone static type-error parity).

### RM023 — Tensors with dimensional safety

Deliver [BIP033](bip033_tensors.md), adding ML-first core `float16`/`bfloat16` scalars and immutable, dimensionally-safe `tensor of (DType, ...)` types across Babble's front end, `java.base`-only runtime, and unified `HIR`/JVM/Wasm backends.

- **Spans:** `BIP033`, `BIP011`, `BIP012`, `BIP013`, `BIP014`, `BIP016`, `BIP017`, `BIP019`, `BIP020`, `BIP021`, `BIP023`, `BIP025`, `BIP027`, `BIP028`, `BIP029`, `BIP034`, `BIP039`, `BIP047`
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

### RM027 — Bounded scalar types (`BIP047` Layer 2)

Deliver the opt-in surface layer of [BIP047](bip047_scalar-bounds.md) (`BIP047-D9`–`D10`, `BIP047-D14`–`D17` settled) on top of the already-shipped Layer 1 disjoint-interval `IntBounds` domain (`BIP047-I1`–`I5`), exposing refined integral types directly in Hierarchy 1 (`BIP044`).

- **Spans:** `BIP047`, `BIP008`, `BIP011`, `BIP012`, `BIP019`, `BIP023`, `BIP025`, `BIP031`, `BIP038`, `BIP044`
- **Depends on:** nothing remaining (Layer 1 `BIP047-I1`–`I5` landed; `RM020` recommended ahead of front-end type-checker additions).
- **Deliverables:**
  - `BIP047-P6`: pure-`SLL` bounded scalar type syntax (`int(> 0, != 5)`, `int(0..<100)`, `char('a'..'z')`) backed by `IntBounds`, set-inclusion subtyping/narrowing in `TypeAlgebra` (erased to unboxed JVM/Wasm primitives), `is`/`as` runtime checks across `Interpreter`/JVM/Wasm, and seeding initial parameter/field/return bounds into Layer 1 CVRP.
  - `BIP047-P7`: derived `range of int(lo..hi)` typing on `BIP031` range literals, `BIP038` `match` exhaustiveness & reachability over bounded scalars, and self-documenting bounded return/parameter types in `BIP019` axioms.
- **Exit criteria:** pure-`SLL` parsing, `.batest.md` specs across all 4 JVM modes and WebAssembly 3.0 covering subtyping, narrowing, `is`/`as`, `match` exhaustiveness, and CVRP integration, with zero boxing overhead on erased bounded scalars.

### RM028 — Formal verification

Settle [BIP046](bip046_formal-verification-strategies.md) (`BIP046-Q1`–`Q6`) and establish machine-checked verification across Babble's static hierarchies, optimizer rewrite rules, core semantics, and upcoming structured parallelism — completely outside `babble-runtime.jar` and normal `mvn test`.

- **Spans:** `BIP046`, `BIP007`, `BIP014`, `BIP016`, `BIP027`, `BIP031`, `BIP032`, `BIP041`, `BIP042`, `BIP043`, `BIP044`, `BIP047`
- **Depends on:** nothing remaining for `BIP046-P1`–`P3`; `BIP046-P4` is designed to precede `RM017` (`BIP043` implementation).
- **Deliverables:**
  - `BIP046-P1`: settle primary ITP & companion tools (`BIP046-Q1`–`Q6`, optionally via a comparative 2-tool pilot), containerized zero-`sorry`/zero-`admit` workspace, and mechanized Tier 1 `BIP044` lattices (`Purity`, `EffectSet`, `SymbolicEffectSummary`, `ModalKindTable`, `TypeVariance`, core `TypeAlgebra` + `frozen`).
  - `BIP046-P2`: SMT / bitvector verification of `AlgebraicRules`, `AlgebraicVerifier` transfer functions, `BIP042` `PipelineRules` `R1`–`R8`, and `BIP047` `IntBounds` / `IntBoundsArithmetic`, locking any discovered counterexamples into `src/test/batest/soundness/`.
  - `BIP046-P3`: "Featherweight Babble" core calculus covering `BIP044`'s 7 cross-hierarchy bridges (Progress, Preservation, Deep Immutability, Heap-Frame Non-Interference, No Heap Pollution) plus an executable VGD differential oracle wired into `BIP032`/`-crib`.
  - `BIP046-P4`: pre-implementation Data-Race Freedom proof for draft `BIP043` (`parallel (...)`, `Send`/`Sync`, `@THREADSAFE`, scoped `unique` borrowing) and optional TLA+ / PlusCal model checking of `BIP043`'s chunking & fail-fast cancellation runtime protocol.
- **Exit criteria:** reproducible containerized proof check with zero `sorry`/`admit`/untrusted axioms, and any SMT/VGD counterexamples regressed in `src/test/batest/soundness/`.

### RM029 — Native compilation (LLVM IR, Perceus RC & tiny-footprint targets)

Settle [BIP050](bip050_compiling-to-native.md) (`BIP050-Q1`–`Q7`) and add whole-program native AOT compilation directly from unified structured `HIR` via a pure-Java textual LLVM IR (`.ll`) emitter + `clang`/`lld` targeting `x86-64`, `ARM64`, implicit SIMD auto-vectorization, and stretch tiny-footprint `ESP32` / static no-GC profiles.

- **Spans:** `BIP050`, `BIP006`, `BIP007`, `BIP014`, `BIP016`, `BIP018`, `BIP020`, `BIP022`, `BIP024`, `BIP025`, `BIP028`, `BIP029`, `BIP031`, `BIP033`, `BIP034`, `BIP038`, `BIP039`, `BIP040`, `BIP041`, `BIP042`, `BIP043`, `BIP044`, `BIP047`
- **Depends on:** `RM018` (`BIP025` Portable Core). Independent of `BIP015` and `BIP018`.
- **Deliverables:**
  - `BIP050-P1`: generalize `WasmPortabilityChecker` → shared `PortabilityChecker`, add `CompilationTarget.NATIVE`, pure-Java textual `.ll` emitter (`org.babblelang.llvm`) with `BIP029` `ll` goldens and `opt -passes=verify`, minimal C runtime + Boehm GC (`-gc boehm`), scalars, closures, `BIP024` tail calls, and uniform explicit error-return `BIP028` exceptions.
  - `BIP050-P2`: full Portable Core lowering (objects, `record`s with `FbipReusePass` `RecordReuse`, interfaces/itables, covariant arrays, Compact Strings, shared Babble-written core collections & ranges, `match`, `init`, multi-module linking) + byte-identical `examples/raytracer/assets/scene.ppm` on `x86-64` and `ARM64`.
  - `BIP050-P3`: `BIP044`/`BIP047` LLVM attributes (`memory(none)`, `nounwind`, `noalias`, `!invariant.load`, `!range`/`llvm.assume`) unlocking implicit SIMD auto-vectorization (`AVX2`/`AVX-512`, `NEON`/`SVE`), zero-grammar-change `axiom native.c.<sym>` C FFI, and portable `.batest.md` / `-crib` CI parity.
  - `BIP050-P4`: ownership-driven Perceus RC + ORC trial-deletion cycle collector (`-gc perceus`) exploiting `unique`, `@BORROWED`, `frozen`, and `ModalKindTable` acyclicity.
  - `BIP050-P5` *(stretch)*: compile-time `NoGcChecker` (`-gc none`) for deterministic `unique`/stack-only Babble targeting `ESP32` (`riscv32-esp-elf` / Espressif LLVM `Xtensa`).
- **Exit criteria:** 100% portable `.batest.md` parity across `interpret`, JVM `-O0`/`-O1`/`-O2`, Wasm `-O1`/`-O2`, and Native `-O1`/`-O2` (`opt -passes=verify` clean), zero new Maven dependencies, and byte-identical `examples/raytracer/assets/scene.ppm` benchmarked against HotSpot C2 `-O2`.

### RM030 — Stack traces, debug info, rich diagnostics & deterministic obfuscation

Deliver [BIP049](bip049_debug-info-stack-traces-and-diagnostics.md) (`BIP049-D1`–`D10` settled; settle `BIP049-Q1`–`Q5`), establishing three explicit build profiles (`-dbg`, readable default release, and stretch opt-in `-obfuscate`) with source-faithful Babble stack traces, rich source diagnostics, full JVM/Wasm debug metadata, and mapping-file-free `-deobfuscate`.

- **Spans:** `BIP049`, `BIP001`, `BIP004`, `BIP006`, `BIP008`, `BIP014`, `BIP024`, `BIP025`, `BIP028`, `BIP029`, `BIP038`, `BIP039`, `BIP040`, `BIP041`
- **Depends on:** nothing remaining (independent parallel track across `Interpreter`, JVM compiler, `babblec`, and WebAssembly 3.0).
- **Deliverables:**
  - `BIP049-P1`–`P2`: `java.base`-only `BabbleStackTrace` demangler (`-Dbabble.stackTrace=none|babble|full`, default `babble` in CLI/AOT/REPL, single-line preserved for JSR-223/`.batest.md`), lightweight `Function.invoke` frame stack in `Interpreter`, `InlineSite` chain on `ExprMeta` fixing cross-module inline attribution, and `-dbg` SMAP + compact inline-frame reconstruction.
  - `BIP049-P3`–`P4`: non-overlapping JVM `LocalVariableTable` / `LocalVariableTypeTable` on generated Babble classes under `-dbg` (respecting `HirSlotAllocator`), Wasm `-dbg` wiring to extended `name` subsections + zero-dependency Source Map v3 (`.wasm.map`), and auto-TTY `DiagnosticRenderer` (source snippets, carets, secondary provenance notes, Levenshtein typo hints, `-Dbabble.diagnostics=auto|rich|plain`).
  - `BIP049-P5`–`P6` *(stretch)*: deterministic `babblec -obfuscate` (ProGuard-style `-keep` rules, hard ABI boundaries, R8-style dense synthetic per-method line compaction, embedded Build ID `[build:xxxxxxxx]`, optional `-write-map`) and `babble -deobfuscate` reconstructing full Babble stack traces directly from `(obfuscated trace + matching source checkout)` with Build ID verification.
- **Exit criteria:** multi-mode stack-trace parity across `interpret`, `-O0`, `-O1 -dbg`, and `-O2 -dbg`; valid JVM LVT/SMAP (`CheckClassAdapter` + JDWP probe) and Wasm `name`/`.wasm.map` (`WasmVerifier` + Node.js); reproducible `-obfuscate` jars/Wasm with 100% round-trip `-deobfuscate` parity and Build ID mismatch rejection; `RuntimeBoundaryTestCase` clean.

### RM033 — Sound core: 2×3 capabilities, `AliasHeap` & `TypedTree` (`BIP053`)

Deliver [BIP053](bip053_unified-capabilities-alias-heap-and-typed-tree.md) (draft: `BIP053-D1`–`D5` and `D10`–`D11` await review, `BIP053-Q2` settled; `BIP053-I1` landed, `BIP053-P2`–`P3` landing in order), making Babble's own type and effect system sound in isolation by eliminating the three core fault lines exposed by `BIP032` Round 22 after `RM032` (`BIP052`) landed: migrating all five front-end analyzers plus `HirBuilder` onto a single AST-free structured `TypedTree`, replacing flat `Reachability.Origin` with an `AliasHeap` points-to graph supporting sound strong updates, and unifying Babble's reference capabilities into a 2×3 grid that retires `frozen`. Java reaches the core only through `CallContract`s from an external provider (`BIP053` §3); Java interop itself is `RM034`.

- **Spans:** `BIP053`, `BIP007`, `BIP008`, `BIP012`, `BIP015`, `BIP016`, `BIP027`, `BIP032`, `BIP036`, `BIP038`, `BIP040`, `BIP043`, `BIP044`, `BIP050`, `BIP052`
- **Depends on:** `RM032` (`BIP052` landed). Recommended ahead of `RM014` (`BIP015`), `RM017` (`BIP043`), `RM029` (`BIP050`), and `RM034` (`BIP054`).
- **Deliverables:**
  - `BIP053-I1`: canonical AST-free structured `TypedTree` (`org.babblelang.analysis.typed`, built by `TypedTreeEmitter` from each `TypingPass`'s side maps — retiring `TypedProgram` and the separate `TypingResults` class (`BIP053-Q2` option (a)) — with a minimal `StructuredFlow<S>` join, completed in `BIP053-P2`) migrating `FieldInitAnalysis`, `EffectCallGraph`, `CoreEffectAnalyzer` (retiring `EffectBodyWalker` and migrating its 5 ANTLR-walking effect helpers), `AlgebraicTermExtractor` + `ScpTerminationExtractor` (replacing `EffectAstExtractors` and PR #277's `ScpAstExtractor`), and `HirBuilder`/`HirDeclLowerer`/`HirCallLowerer`/`HirMatchLowerer`, locking all of them AST-free in `ArchitectureBoundaryTestCase`.
  - `BIP053-P2`: finite-height `AliasHeap` (`NodeId` with per-root `Region`s and recency-abstracted allocation sites, `Ownership`, `HeapNode`, `ValueRef`, root-based `exposes`/`owners` provenance, and the `isDeeplyUnique` query that `BIP053-P3`'s `freeze` relies on), built on `TypedTree`, with sound strong field updates and Tier 3 `AliasHeapPropertyTestCase` laws, retiring `Reachability.Origin` / `PathKey` / `Provenance`.
  - `BIP053-P3`: unified 2×3 `{const, mut} × {unique, @BORROWED, shared}` capability grid (`Capability.java`: a transfer relation at binding points whose 6×6 matrix derives from one rule with `mut shared ⇒ const shared` ❌, a view relation under type constructors, joins, and viewpoint adaptation; `freeze: fn (t: mut unique T): unique T` gated by `AliasHeap` deep uniqueness; borrow liveness for returned borrows; uniform defaults with no `readonly`, `borrow`, or `const` keyword (`unique T` becomes immutable, `mut unique T` mutable); capability-preserving narrowing and `as`), retiring `frozen`, `Type.Frozen`, `Bridge 3`, and `readOnlyNarrowedKeys`, plus migrating `examples/raytracer/` (removing 32 `frozen` annotations), `axioms/builtins.ba`, and `src/test/batest/`.
- **Exit criteria:** `ArchitectureBoundaryTestCase` enforcing AST-free analyzers, `org.babblelang.analysis.typed.*`, and `org.babblelang.ir.hir.*`; `CapabilityMatrixPropertyTestCase` and `AliasHeapPropertyTestCase` green; pure-`SLL` `ParserGrammarTestCase` green; `-crib` `>= 90%` coverage and preemptive `BIP032` trials (`0` escapes) per phase; full `./src/tools/ci_gate.sh` and byte-identical `examples/raytracer/assets/scene.ppm` on JVM and WebAssembly 3.0.

### RM034 — Java interop on the sound core (`BIP054`)

Deliver [BIP054](bip054_java-interop-on-a-sound-core.md) (draft: `BIP054-D3`–`D4` proposed, `BIP054-Q1`–`Q8` open): Java is unverified by default and gets the top contract, stated in `RM033`'s capability terms; precision comes back through pockets whose facts are labelled verified (Babble-compiled classes, bytecode analysis, runtime boundary checks) or trusted (curated axioms).

- **Spans:** `BIP054`, `BIP019`, `BIP028`, `BIP030`, `BIP032`, `BIP036`, `BIP052`, `BIP053`
- **Depends on:** `RM033` for `BIP054-P2`–`P4`; `BIP054-P1` depends on nothing.
- **Deliverables:**
  - `BIP054-P1`: split `AxiomParser` out of `AxiomData` (`BIP036-P9`, adding `AxiomData` to `AST_FREE_ANALYSIS_CORES`), add `unordered` (`CLASS_WORD_ORDER`) and `aliasesElements` (`EFFECT_WORD_ORDER`) axioms in `curated.ba`, infer `throwsJavaError` in `BytecodeEffectAnalyzer` across SCCs, and delete every remaining hardcoded JDK class/method whitelist in `JavaEffectResolver` and `JavaCallLowering`.
  - `BIP054-P2`–`P4` (tentative): tier-labelled contracts, top contract by default, then pockets, as the open questions settle.
- **Exit criteria:** `AxiomsTestCase` and `ArchitectureBoundaryTestCase` (AST-free `AxiomData`) green; zero hardcoded JDK tables; `-crib` `>= 90%` coverage and preemptive `BIP032` trials against the provider (`0` escapes) per phase; full `./src/tools/ci_gate.sh` and byte-identical `scene.ppm`.

### RM035 — Multi-module Maven split & `babble-maven-plugin` (`BIP055`)

Deliver [BIP055](bip055_multi-module-maven-and-babble-plugin.md) (`BIP055-D1`–`D9` settled; `BIP055-P1`–`P5` planned), splitting Babble into an 8-module Maven reactor (`babble-runtime`, `babble-core`, `babble-backend-jvm`, `babble-backend-wasm`, `babble-cli`, standalone `babble-crib`, `babble-maven-plugin`, and `babble-tests`) and creating a `javac`-style `babble-maven-plugin` for compiling `.ba` source trees, formatting `.ba` files, and packaging standalone JVM JARs and WebAssembly 3.0 bundles.

- **Spans:** `BIP055`, `BIP006`, `BIP009`, `BIP018`, `BIP025`, `BIP035`, `BIP041`, `BIP051`
- **Depends on:** nothing remaining (supersedes `BIP018-P1`'s draft module split ahead of `RM016`).
- **Deliverables:**
  - `BIP055-P1`: `ServiceLoader` backend SPIs (`JvmScriptBackend`, `AotBackend` in `org.babblelang.compiler`, plus `SelfHostedEngineBackend` in `org.babblelang.engine`), `babble.classLoader` target-classpath plumbing through analysis, and `JvmAotCompiler.compileDirectory(...)` + optional-`mainKey` `ProgramIndex` for library builds.
  - `BIP055-P2`: 8-module Maven reactor under `org.babblelang:babble-parent`, `java.base`-only `module-info.java` on `babble-runtime` (`Automatic-Module-Name` + zero split packages elsewhere), standalone `babble-crib`, per-module unit tests, and `babble-tests` `-Pbatest` 7-scope `jacoco:report-aggregate` gate + CI updates.
  - `BIP055-P3`: `babble-maven-plugin` (`compile`, `test-compile`, `package-jar`, `compile-wasm`, `format`, `format-check`), isolated project `URLClassLoader`, fingerprinted whole-root skip + stale `.class` pruning, and `maven-invoker-plugin` integration tests in `src/it/`.
  - `BIP055-P4`: standalone `examples/raytracer/pom.xml` and `examples/babblebabble/pom.xml` (extracting `babblebabble` out of the core reactor, amending `BIP035-D2`) dogfooding `babble-maven-plugin` across Java, `.ba`, standalone JARs, and WebAssembly 3.0.
  - `BIP055-P5`: per-module reverse-dependency incremental recompilation in `babble-maven-plugin`.
- **Exit criteria:** `mvn -B verify -PO2` and `./src/tools/ci_gate.sh` green across all modules; all 7 `-Pbatest` scopes meet their gates with zero lowered floors; zero split packages and `jlink`-ready `babble-runtime`; all `babble-maven-plugin` `src/it/` scenarios, `examples/raytracer/pom.xml` (byte-identical `assets/scene.ppm`), and `examples/babblebabble/pom.xml` (portability, parse/runtime parity, M2/M3/M5) passing.

### RM036 — Enumerations (`enum`) (`BIP056`)

Deliver [BIP056](bip056_enums.md) (`BIP056-D1`–`D14` settled; `BIP056-P1`–`P5` planned), adding first-class closed nominal `enum` declarations — both symbolic (`enum (...)`) and value-backed (`enum of T (...)`, including heterogeneous unions like `enum of int | string` and deeply immutable `record`s, with distinct backing values and explicit constant aliases `def ALIAS = CANONICAL` excluded from `values()` and accepted by `valueOf()`) — with methods, `implements`, declaration-order total ordering with smart `ValueOrder` compiler delegation, exhaustive `BIP038` `match` checking (including relational patterns), real JVM `java.lang.Enum` + `TABLESWITCH`, WebAssembly 3.0 WasmGC struct singletons + `br_table`, `-O1`/`-O2` constant/bounds/E-graph optimizations, and `std` `*ErrorKind` migration.

- **Spans:** `BIP056`, `BIP002`, `BIP008`, `BIP012`, `BIP016`, `BIP025`, `BIP034`, `BIP035`, `BIP038`, `BIP039`, `BIP042`, `BIP044`, `BIP047`, `BIP051`, `BIP052`, `BIP053`
- **Depends on:** nothing remaining (`BIP035-I1`–`I5` `babblebabble`, `BIP051` stdlib, `BIP052` `CallContract`, and `BIP053-I1` `TypedTree` are already landed).
- **Deliverables:**
  - `BIP056-P1`: pure-`SLL` `enum` grammar (`Babble.g4`), `Babblefmt`, `ClassShape.Kind.ENUM`, `TypeNode`/`TypedModuleSummary`, nominal typing, deeply-immutable `of T` & pure initializer validation, declaration-order comparison & `ValueOrder` monotonicity analysis, zero-capture & `ModalKindTable` deep immutability, and AST-free `TypedTree` emission.
  - `BIP056-P2`: `BIP038` `match` integration (`MatchTyper` qualified enum constants, `MatchExhaustiveness` `Pat.BabbleEnumConst` across top-level/`E?`/unions/nested records/sequences/relational arms, witnesses, reachability, narrowing, `MatchEffectAnalyzer`).
  - `BIP056-P3`: `Interpreter` (`BabbleEnumType`/`InterpretedEnumConstant`), `babblebabble` (`BIP035`) parity, target-neutral `HIR` (`HirEnumInfo`, `HirPattern.BabbleEnumConst`, `HirVerifier`, `HirCanonicalPrinter`), and JVM backend (`ClassGen` real `java.lang.Enum<E>`, `MatchEmitter` O(1) `ordinal() + TABLESWITCH`, `babblec` AOT).
  - `BIP056-P4`: `-O1`/`-O2` optimizer (`HirConstFolder`, `HirSccpPass` constant propagation + `IntBounds [0, N-1]` on `.ordinal` and disjoint-interval bounds on integer `.value`, `HirEGraphSimplifyPass` `ValueOrder` laws) and WebAssembly 3.0 backend (`WasmObjectSystem` immutable struct globals, `WasmMatchEmitter` `br_table` on `wasm-js` and `wasm-bare`).
  - `BIP056-P5`: `std` `*ErrorKind` migration (`IoErrorKind`, `NetErrorKind`, `SysErrorKind`, `FfiErrorKind`), dogfooding across `babblebabble` (`TokenKind`, `ValKind`, `FlowSignal`, `CoreCollectionKind`, etc.) & `examples/raytracer/` (`Axis`, `SceneId`), full `.batest.md` positive & adversarial (`BIP032`) suites, and `README.md`/`docs/ARCHITECTURE.md`/`BIP044`/`BIP045` updates.
- **Exit criteria:** `ParserGrammarTestCase` (pure `SLL`), `FormatterTestCase`, `ArchitectureBoundaryTestCase`, `StdContractTestCase`, and `-Pbabblebabble` (`BabbleBabbleParityTestCase`, `BabbleBabbleSelfHostTestCase`, `BabbleBabbleWasmTestCase`) green; `-crib` `>= 90%` coverage and preemptive `BIP032` trials (`0` escapes) per phase; full `./src/tools/ci_gate.sh` (4 JVM modes + WebAssembly 3.0 `-O1`/`-O2` + 7-scope coverage gate) and byte-identical `examples/raytracer/assets/scene.ppm`.

### Backlog awaiting a BIP

Planned work no BIP specifies yet, gathered from decisions of implemented BIPs, the [README](../../README.md)'s planned features and ray-tracer lessons, and [AGENTS.md](../../AGENTS.md)'s known issues. An item a milestone needs gets its BIP when that milestone starts; the others can be proposed at any time.

|                                                        Item                                                         |                                         Source                                         | Needed by |
|---------------------------------------------------------------------------------------------------------------------|----------------------------------------------------------------------------------------|-----------|
| Destructuring definitions, including `for (k, v) in m`                                                              | `BIP005-D3`, `BIP013` §8 (can reuse `BIP038` patterns)                                 | —         |
| Babble `sealed interface` declarations *(native `enum`s specified in `BIP056`)*                                     | `BIP038-D3` (the `permittedSubtypes` hook of its exhaustiveness checker)               | —         |
| `yield` generator functions                                                                                         | `BIP013`, [README](../../README.md)                                                    | —         |
| Labelled `break` / `continue` for nested loops                                                                      | `BIP013-D10`                                                                           | —         |
| Bare names for a class's own members in its body                                                                    | [README](../../README.md) ray-tracer lessons, `BIP040` §1.3                            | —         |
| Structural object types                                                                                             | `BIP003` §6, `BIP002-D13`                                                              | —         |
| Indexing and slice syntax on `array of T`, `list`, `map`, `string` and `tensor`                                     | `BIP008` §5.1, `BIP033` §12 (`BIP020` has `get`/`set`; `BIP031` has ranges for slices) | —         |
| Optional `identity(...)` monoid clause on `associative`                                                             | `BIP007-D3`, `BIP043-Q5`                                                               | —         |
| Constant / loop-invariant loop-condition checks for `forever`                                                       | `BIP024` §8                                                                            | —         |
| E-graph pipeline extensions: 4-way / `commutative` multi-accumulator reduction & `PIPE_FLAT_MAP` nested-loop fusion | `BIP042-Q9`, `BIP042-Q10`                                                              | —         |
| Babble macros & compiled `comptime` evaluation                                                                      | `BIP014-D4`, `BIP015` §7.3                                                             | —         |
| IDE / Language Server Protocol (LSP) support & error-resilient parsing                                              | `BIP015` §7.2, `BIP004` §8                                                             | —         |
| Functional automatic differentiation (`grad`, `valueAndGrad`, `vjp`, `jvp`) over immutable tensors                  | `BIP033-D13`, `BIP033` §10.3, §12                                                      | —         |
| Optional StableHLO / XLA (PJRT) region backend and `BIP018` SIMD/FFM tensor backends (`std/nn`, quantized dtypes)   | `BIP033` §9.2, §10.2, §12, `BIP018`                                                    | —         |
| WebAssembly follow-ups: `-target wasm-wasi`, `i31ref` small-int boxing, and Wasm threads                            | `BIP025-D5`, `BIP025-D8`, `BIP025` §11                                                 | —         |
| Pure-JDK FFM terminal line editing (replacing `jline-terminal-jni`) & optional Multi-Release JAR distribution       | `BIP018` §3.1, `BIP018-D1`                                                             | —         |
| Cross-JAR Babble library imports & `.bameta` serialized `TypedModuleSummary` ABI                                    | `BIP055-D5`, `BIP055` §10 (after `BIP053`/`BIP054`)                                    | —         |
