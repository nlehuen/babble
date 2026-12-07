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

### Lifecycle folders

Every BIP lives in one of six lifecycle-numbered subfolders under `docs/design/`:

|      Folder       | Mermaid class |                                                          Meaning                                                          |
|-------------------|---------------|---------------------------------------------------------------------------------------------------------------------------|
| `01-drafts/`      | `draft`       | Open design proposal with unsettled `BIP###-Q#` questions and no implemented phases.                                      |
| `02-decided/`     | `decided`     | All questions settled (`BIP###-D#`), ready for implementation (`BIP###-P#`).                                              |
| `03-in-progress/` | `partial`     | Partially implemented (`BIP###-I#` landed and remaining `BIP###-P#` work).                                                |
| `04-implemented/` | `implemented` | Fully implemented active specification that accurately describes today's codebase.                                        |
| `05-reference/`   | `reference`   | Living cross-cutting conceptual or field-guide reference (`BIP044`, `BIP045`).                                            |
| `06-archived/`    | `archived`    | Historical record (superseded as a whole, completed one-off refactoring/migration, or rewritten by newer canonical BIPs). |

**Agent guidance:** Consult `05-reference/` and `04-implemented/` for current design truth (and `01-drafts/`–`03-in-progress/` when working on upcoming or active proposals). Skip `06-archived/` during normal engineering unless researching historical rationale; each archived BIP begins with a `> [!NOTE]` banner pointing to its current replacement.

When a BIP transitions between folders, move it and rewrite all Markdown/Mermaid links with:

```bash
python3 src/tools/move_bip.py --dry-run BIPNNN 03-in-progress   # preview
python3 src/tools/move_bip.py BIPNNN 04-implemented             # move & rewrite links
python3 src/tools/move_bip.py --check                           # verify folders, README, and links
```

When archiving a BIP into `06-archived/`, also add a short `> [!NOTE]` archived banner below its title pointing to the superseding or current docs. Java and ANTLR source comments reference path-free `BIP###` IDs (never `docs/design/...` paths) so BIP transitions remain docs-only.

### Relationship graph conventions

Whenever a BIP is added, changes status, or adds a dependency/amendment/supersession, update the [BIP relationship graph](#bip-relationship-graph) using these rules:

- **Layout & nodes:** `flowchart BT` (foundations at the top, newer proposals below). Every BIP has a two-line node (`BIP###["BIP###\nShort title"]`, or stadium pill `BIP###(["..."])` for reference/informational BIPs) and a `click BIP### "0X-<category>/bip###_slug.md"` link matching its folder.
- **Status colors** (assign each node to exactly one Mermaid `class`; always keep explicit `color:` so labels stay legible in both light and dark themes):

|     Class     |   Color    |                                        Style                                        |                                  When to use                                  |
|---------------|------------|-------------------------------------------------------------------------------------|-------------------------------------------------------------------------------|
| `implemented` | Green      | `fill:#d4edda,stroke:#2e7d32,stroke-width:1.5px,color:#1b4332`                      | Fully implemented.                                                            |
| `partial`     | Yellow     | `fill:#fff3cd,stroke:#c69500,stroke-width:1.5px,color:#533f03`                      | Partially implemented (`BIP###-I#` landed and `BIP###-P#` or open work left). |
| `decided`     | Red        | `fill:#f8d7da,stroke:#c62828,stroke-width:1.5px,color:#6b111a`                      | All questions settled (`BIP###-D#`), implementation planned (`BIP###-P#`).    |
| `draft`       | Dashed red | `fill:#fdecef,stroke:#c62828,stroke-width:1.5px,stroke-dasharray:5 3,color:#6b111a` | Draft with open `BIP###-Q#` questions.                                        |
| `archived`    | Grey       | `fill:#e2e3e5,stroke:#6c757d,stroke-width:1.5px,color:#383d41`                      | Archived in `06-archived/` (superseded, one-off refactoring, or rewritten).   |
| `reference`   | Blue pill  | `fill:#d6e9f8,stroke:#1565c0,stroke-width:1.5px,color:#0d3c61`                      | Active informational or reference specification (stadium node `([...])`).     |

- **Relationship arrows** (always directed from the newer or downstream BIP `A` to the earlier or upstream BIP `B`; never add duplicate edges between the same pair):

| Relationship |     Mermaid syntax      |                                                       Meaning & maintenance rule                                                        |
|--------------|-------------------------|-----------------------------------------------------------------------------------------------------------------------------------------|
| Depends on   | `A --> B`               | `A` directly depends on `B`. Transitively reduce redundant `-->` edges to keep the graph readable, and keep `-->` acyclic.              |
| Amends       | `A -.->\|amends\| B`    | `A` extends, refines, redesigns, or retires specific parts or decisions of `B`, while `B` remains active (`B` stays its current color). |
| Supersedes   | `A ==>\|supersedes\| B` | `A` replaces `B` as a whole, moving `B` to `06-archived/` (`archived`, grey).                                                           |

## Where Babble stands

- **Execution:** a Java tree-walking interpreter (the reference implementation), `babblebabble` (`BIP035-I1`–`I5`, a 100% portable pure-Babble interpreter with Level-2 meta-circular self-hosting and a browser WebAssembly playground), and a compiler to JVM bytecode through a span-carrying AST-free `TypedTree` (`BIP053-I1`) and unified typed `HIR` (`-O0`, `-O1` default, `-O2` with `HirSccpPass` disjoint-interval `IntBounds` CVRP & WebAssembly 3.0 BCE (`BIP047-I1`–`I5`), dominator-scoped `HirAeGraphPass`, and E-graph `PipelineRewritePass`), ahead-of-time jars (`babblec`), and WebAssembly 3.0 (`-O1` and `-O2`), all over a `java.base`-only runtime.
- **Language:** classes, `record`s, `enum`s (symbolic and value-backed `enum of T`, `BIP056-I1`–`I5`), objects and interfaces with dedicated `init` constructors (`BIP040`) and two-way Java interop; modules and a 4-layer portable standard library (`std/atoms`, `std/math`, `std/text`, `std/collections`, `std/func`, `std/ffi`, `std/sys`, `std/time`, `std/io`, `std/net`) with `babble.path` (`-I`, `BIP051`); `for` loops with `break` and `continue`; `try`/`catch`/`finally`; expression-oriented `match` pattern matching with exhaustiveness (including native `enum`s and discrete enum ranges), destructuring, and `x in c` / `x not in c` membership operators (`BIP038`); native C/Java bitwise operators; optional, named, variadic and overloaded arguments; self tail calls; `literally (...)` optimization barriers and `forever (...)` (`BIP048`); immutable `def` and mutable `var`; multiline and raw strings.
- **Types:** mandatory static typing with nullables (`T?`, `T!`), unions, intersections, generics, aliases and flow-sensitive narrowing, over nine core scalars, five core collections, `array of T` and covariant `range of T` (`lo..hi`, `lo..<hi`, floored `mod` and `//`).
- **Effects:** inferred, pure-by-default effects and algebraic properties unified around an AST-free `CallContract` / `CallTransfer` engine with capture-carrying origins (`BIP052`), 2×3 reference capabilities (`{const, mut} × {unique, borrowed, shared}` with `AliasHeap`-gated `freeze`, `BorrowLiveness`, and canonical AST-free `TypedTree`, `BIP053`), termination checking, and curated or bytecode-inferred axioms for Java code.
- **Tooling:** an interactive mode, a formatter, a static `-dev-server`, `.batest.md` specifications run in every mode (including `-Pbabblebabble`) with `HIR`/`wat` goldens, `babble equivalent` blocks (`BIP029-I6`) and a coverage gate across 7 scopes (`80%+` line and branch from `.batest.md` alone, `90%` combined with the Java unit tests, `98%` for the Interpreter, branches ratcheted up to target), plus `-crib` (`BIP041-I1`–`I6`) for millisecond multi-mode execution, JDWP Java & stdlib `.ba` coverage probing, and exact branch credit from suite baselines (`probeBaseline=`).

## BIP index

### Drafts (`01-drafts/`)

|    BIP     |                                                              Title                                                               |    Date    |                                                        Status                                                         |                                                                                                                                                                                                                                    Summary                                                                                                                                                                                                                                    |
|------------|----------------------------------------------------------------------------------------------------------------------------------|------------|-----------------------------------------------------------------------------------------------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP015** | [Keeping the AST in the front end](01-drafts/bip015_ast-in-the-front-end.md)                                                     | 2026-11-19 | Draft (`BIP015-Q1`, `Q3`–`Q8` open; `Q2` moot)                                                                        | Keeps the AST on the front-end side (`BIP053-I1` already achieved §1.1 layering across all 5 analyzers + `HirBuilder`, and `BIP035-I1`–`I5` proved Option 6 in 3.3k LOC), narrowing the front-end decision to Option 1 (keep ANTLR4) vs. Option 6 (port `babblebabble`'s Pratt parser to Java) ahead of `BIP026-P2` (`RM046`).                                                                                                                                                |
| **BIP050** | [Compiling Babble to native](01-drafts/bip050_compiling-to-native.md)                                                            | 2026-11-30 | Draft (`BIP050-Q1`–`Q7` open; `BIP050-P1`–`P5` tentative; `Q3` namespace settled by `BIP051-D20`)                     | Standalone native AOT compilation via pure-Java `HIR` → textual LLVM IR `.ll` + `clang`/`lld` in sibling `babble-backend-native` (`AotBackend` SPI from `BIP055`), phased MM (`-gc boehm` → `-gc perceus` + ORC leveraging `BIP051` acyclic stdlib & `BIP053` `const unique` → stretch `-gc none` `ESP32`), Compact Strings, explicit error-return exceptions, implicit SIMD auto-vectorization via `BIP044`/`BIP047` attributes, and `axiom native.c.<sym>` C FFI (`RM043`). |
| **BIP054** | [Java interop on a sound core: unverified by default, pockets of verification](01-drafts/bip054_java-interop-on-a-sound-core.md) | 2026-12-02 | Draft (`BIP054-D1`–`D2` settled; `D3`–`D4` proposed; `BIP054-Q1`–`Q8` open; `BIP054-P1` planned, `P2`–`P4` tentative) | First phase (`BIP054-P1`, ready now in `RM034`): `AxiomParser`/`AxiomData` AST split (`BIP036-P9`), declarative `unordered`/`aliasesElements` JDK axioms, bytecode-inferred `throwsJavaError`, deleting remaining hardcoded JDK whitelists. Remaining phases (`BIP054-P2`–`P4`, `RM038`): tiered `VERIFIED`/`TRUSTED` contracts, top contract by default, and verification pockets over `BIP053`'s capability core.                                                           |

### Decided (`02-decided/`)

|    BIP     |                                                           Title                                                            |    Date    |                                                        Status                                                        |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                Summary                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                |
|------------|----------------------------------------------------------------------------------------------------------------------------|------------|----------------------------------------------------------------------------------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP018** | [Tracking Java improvements](02-decided/bip018_tracking-java-improvements.md)                                              | 2026-11-20 | Decided (`BIP018-P0`–`P4` planned; `BIP018-D8` superseded by `BIP020-D18`; `BIP018-P1` split superseded by `BIP055`) | Multi-JDK CI (`BIP018-P0`, `RM034`), Babble editions (`Babble 21`/`25` with zero-ASM Class-File API, `ScopedValue`, `lazy def`/`scoped def`, `std/ffi/c` FFM in `RM040`), and `Babble 28` (`StructuredTaskScope`) + Valhalla (`JEP 401`/`539`) (`RM042`).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                             |
| **BIP033** | [Tensors as core types with dimensional safety](02-decided/bip033_tensors.md)                                              | 2026-11-25 | Decided (`BIP033-P1`–`P6` planned)                                                                                   | Core `float16`/`bfloat16` scalars and immutable `tensor of (DType, ...)` types with static/symbolic/dynamic/labeled shapes, E-graph algebraic dim solving, scalar + labeled-subset broadcasting, `matmul`/`einsum`, `const unique` FBIP reuse (via `BIP053`), and a `java.base` strided runtime behind `TensorBackend` SPI in `babble-runtime` (`RM045`).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                             |
| **BIP063** | [JVM C2-aware HIR inlining cost model](02-decided/bip063_jvm-c2-aware-hir-inlining.md)                                     | 2026-12-07 | Decided (`BIP063-D1`–`BIP063-D6` settled; `BIP063-P1`–`BIP063-P2` planned)                                           | Target-aware JVM bytecode cost model for `InlinePass` (`CompilationTarget.JVM` only; `WASM_JS`/`WASM_BARE` unchanged): `JvmBytecodeEstimator` in `babble-core` calibrated to final post-`BIP064` + post-`BIP065` weights (`3 B` direct static/virtual calls, `5 B` interface calls, `7 B` `DirectNew`, `0–1 B` `ProvenConvert`), post-simplification `effectiveDelta` with non-escaping SROA / folding-`Const` / `borrow`-lambda credits, `300 B` (`-Dbabble.jvmInlineBytes=300`) `FreqInlineSize` cliff on callables & constructors vs. `4,000 B` OSR ceiling on one-shot initializers, and priority-ranked pre-scan + cold `Throw`-branch suppression (Stage 3 after `BIP064` & `BIP065`).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                          |
| **BIP065** | [Idiomatic JVM bytecode & synthetic wrapper elimination](02-decided/bip065_idiomatic-jvm-codegen-and-synthetic-cleanup.md) | 2026-12-07 | Decided (`BIP065-D1`–`BIP065-D8` settled; `BIP065-P1`–`BIP065-P5` planned)                                           | Eliminates the ~65%–67% synthetic JVM wrapper/trampoline tax measured across `raytracer`, `babblebabble`, and `babble-zstd` (Stage 2 between `BIP064-I3` and `BIP064-P4`/`BIP063`): ambient `ScriptRuntime.current()` (`ThreadLocal` / `ScopedValue` SPI) & `$babble$rt` removal (`BIP065-P1`); single unprefixed typed JVM method (`<= 240` slots, unlocking 11-param `decodeCompressedBlock` & `createCallEnv`), native JVM descriptor overloading, `CompiledMethod`-free class/interface unification (retiring exact-sig `bm$` bridges & `$m$<name>()`), `3 B` `INVOKESTATIC` capture-free functions, lazy `CallableHandles` `MethodHandle` adaptation, and `condy` `CompiledMethod`/`OverloadSet` constants retiring `$call`, boxed forwarders, `$$Lambda`s, and `<clinit>` `METHOD*` (`BIP065-P2`); `7 B` `DirectNew` (`NEW + <init>`), `$babble$class$static` hoisting (`public Vec3(double, double, double)`), `BabbleClass` `CONSTANT_MethodHandle`s, and `BabbleCompiledObject` defaults (`BIP065-P3`); inline interface defaults & class-nested `lambda$*` retiring `$super$<N>` (`BIP065-P4`); and 1-to-1 Java subpackages `babble.<path>.<stem>` (`<Name>.class` + Kotlin-style `<PascalStem>Ba.class` + `V21` `NestHost` + `module.debug`, `BIP065-P5`). |

### In progress (`03-in-progress/`)

|    BIP     |                                                                    Title                                                                    |    Date    |                                                                                          Status                                                                                           |                                                                                                                                                                                                                                                                                                                                                                                                                            Summary                                                                                                                                                                                                                                                                                                                                                                                                                            |
|------------|---------------------------------------------------------------------------------------------------------------------------------------------|------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP026** | [Multiline strings and string templates](03-in-progress/bip026_multiline-strings-and-string-templates.md)                                   | 2026-11-22 | Partially implemented (`BIP026-I1` landed; `BIP026-Q4`–`Q10` → `BIP026-P2`–`P5` planned)                                                                                                  | Multiline and raw strings landed (`BIP026-I1`, `RM011`). String templates (`t"..."`, lazy placeholders, evaluation policies, `-O1` `StringConcatFactory`) remain (`RM046`).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   |
| **BIP032** | [The Great Escape — adversarial search for inconsistencies in Babble types and effects](03-in-progress/bip032_the-great-escape.md)          | 2026-11-24 | Partially implemented (`BIP032-P1` quarantine, 24 red-team rounds & `EffectLattice`/`CallTransfer` property tests landed; remaining `P1` & `P2`–`P4` planned)                             | Quarantine plumbing and 24 red-team/remediation rounds are locked into `27` `babble-tests/src/test/batest/soundness/` suites (`1` open jailbreak, a tracked design trade-off); remaining Tier 3 suites (`TypeAlgebraPropertyTestCase`, `AxiomSoundnessTestCase`), runtime canary oracles, and the delta-minimizing `-Pescape` soundness fuzzer follow `BIP053` (`RM041`).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                     |
| **BIP035** | [`babblebabble`: a Babble interpreter written in Babble](03-in-progress/bip035_babblebabble.md)                                             | 2026-11-25 | Partially implemented (`BIP035-I1`–`I5` landed in `RM022`; optional `BIP035-P6` planned)                                                                                                  | First-class portable pure-Babble interpreter (19 `WASM_BARE`-clean core modules + 3 host wrappers, 100% parse parity, 0 portable `.batest.md` divergences, byte-identical `scene.ppm`, Level-2 meta-circular self-hosting, Wasm 3.0 playground); `BIP055-I4` (`RM033`) extracted it to standalone `examples/babblebabble/`; optional `BIP035-P6` self-hosted static type checker remains (`RM047`).                                                                                                                                                                                                                                                                                                                                                                                                                                                           |
| **BIP036** | [Compiler simplification, front-end data model and god-class splits](03-in-progress/bip036_compiler-simplification-and-god-class-splits.md) | 2026-11-25 | Partially implemented (`BIP036-I1`, `I3`, `I5`, `I6`, `I7` landed; `BIP036-P2`/`P4` retired; `BIP036-P8` `WasmObjectSystem` & `BIP036-P9` `AxiomData` remaining)                          | Zero files exceed `2,000` LOC (`GRANDFATHERED_CEILINGS` empty), `TypeChecker.resetPass()` retired (`BIP036-I1`), and `I5`/`I6` completed by `BIP052` + `BIP053-I1`; only `WasmObjectSystem` → `WasmDispatchTableGen` (`BIP036-P8`) and `AxiomParser`/`AxiomData` (`BIP036-P9`, owned by `BIP054-P1`) remain in `RM034`, with the `25` other `1,500–2,000`-LOC files absorbed into `periodic-refactor`.                                                                                                                                                                                                                                                                                                                                                                                                                                                        |
| **BIP046** | [Formal verification strategies for Babble](03-in-progress/bip046_formal-verification-strategies.md)                                        | 2026-11-28 | Draft (`BIP046-Q1`–`Q6` open; `BIP046-P1`–`P3`, `BIP046-I4` tentative)                                                                                                                    | Survey and strategic blueprint for formal verification: immediate SMT verification of shipped `AlgebraicRules`/`PipelineRules`/`IntBounds` (`BIP046-P2`, `RM035`), mechanized Tier 1/Featherweight Babble proofs targeting `BIP052` `CallContract` + `BIP053` 2×3 capabilities & `AliasHeap` (`BIP046-P1`/`P3`, `RM041`), and pre-implementation DRF / TLA+ verification of `BIP043` parallelism (`BIP046-I4`, `RM042`).                                                                                                                                                                                                                                                                                                                                                                                                                                      |
| **BIP047** | [Scalar bounds (two-layer interval-with-holes analysis & bounded scalar types)](03-in-progress/bip047_scalar-bounds.md)                     | 2026-11-28 | Partially implemented (Layer 1 `BIP047-I1`–`I5` implemented; Layer 2 `BIP047-P6`–`P7` planned; `BIP047-D1`–`D20` settled)                                                                 | Two-layer scalar bounds over one wraparound-sound `IntBounds` domain (canonical disjoint closed intervals ≤ 16): Layer 1 (`BIP047-I1`–`I5`) shipped `-O2` CVRP, range-literal bounds, `NarrowKind.BOUNDS`, symbolic Wasm 3.0 BCE, `nothrow`-gated LICM/DCE/CSE, inline `div_u`/`rem_u`/`IDIV`/`IREM`, axiom modifiers, and return bounds; Layer 2 (`BIP047-P6`–`P7`) adds pure-`SLL` bounded scalar types (`int(> 0, != 5)`, `int(0..<100)`), `range` typing, `match` exhaustiveness, and bounded `BIP019` axioms (`RM044`).                                                                                                                                                                                                                                                                                                                                  |
| **BIP064** | [Zstandard-driven HIR and JVM backend optimizations](03-in-progress/bip064_zstd-profile-guided-hir-and-jvm-optimizations.md)                | 2026-12-07 | Partially implemented (`BIP064-D1`–`BIP064-D2`, `BIP064-D4`–`BIP064-D7` settled; `BIP064-D3` superseded by `BIP065`; Stage 1 `BIP064-I1`–`BIP064-I3` landed; Stage 3 `BIP064-P4` planned) | Profile-guided HIR and JVM/Wasm backend optimizations uncovered on `babble-zstd` (`BIP060`), coordinated in a 3-stage pipeline with `BIP065` & `BIP063`: Stage 1 lands `HirTryNormalize` empty-stack loop OSR invariant (`While`/`For`), top-level `run$N` chunking/`NameCache`, and same-module `def` constant folding (`BIP064-I1`), `builtins.ba` `nothrow` conversion overloads + unboxed `HirExpr.Convert` / `IntBounds`-proven `HirExpr.ProvenConvert` and throwing cross-module inlining (`BIP064-I2`), and TDZ-safe `var` nominal fields, external `ThisFieldAssign`, and zero-`unwrap`/`requireScope`/void-`null` typed `ArrayOp` (`BIP064-I3`, delegating callable/ctor ABI to `BIP065`); Stage 3 lands `-O2` overlap-safe `ArrayOp.COPY`/`FILL` + JVM `VarHandle` little-endian load/store fusion (`BIP064-P4`, ahead of `BIP063-P1`–`BIP063-P2`). |

### Implemented (`04-implemented/`)

|    BIP     |                                                                              Title                                                                               |    Date    |                 Landed in                 |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                    Summary                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                     |
|------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------|------------|-------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP002** | [The Babble object model](04-implemented/bip002_object-model.md)                                                                                                 | 2026-10-11 | `RM003`, `RM006`                          | Classes, `record`s, objects, interfaces with default methods, and two-way Java interop.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                        |
| **BIP004** | [The interactive mode](04-implemented/bip004_repl.md)                                                                                                            | 2026-11-10 | —                                         | Nested session scopes with per-input inference, line editing, history, completion, `:load` and `:type`.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                        |
| **BIP005** | [Modules](04-implemented/bip005_modules.md)                                                                                                                      | 2026-11-11 | —                                         | File modules with `export` and `import`. The module search path (`BIP005-D5`) landed in `BIP051` (`RM031`); destructuring (`BIP005-D3`) is in the backlog.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                     |
| **BIP006** | [Module sources and ahead-of-time compilation](04-implemented/bip006_module-sources-and-aot.md)                                                                  | 2026-11-14 | —                                         | `ModuleSource`s and `babblec`, whose reproducible jars run on a plain JRE. The Maven plugin and incremental builds (`BIP006-D8`) are specified in `BIP055` (`RM033`/`RM038`); native compilation (including GraalVM native-image evaluation) is covered by `BIP050` (`RM043`).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                 |
| **BIP008** | [Removing dynamic typing](04-implemented/bip008_static-typing.md)                                                                                                | 2026-11-16 | —                                         | Mandatory static typing: `any`, `T?`, unions, narrowing, generics and call-site inference. Indexing syntax (§5.1) is in the backlog.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                           |
| **BIP011** | [Babble core types](04-implemented/bip011_core-types.md)                                                                                                         | 2026-11-18 | `RM005`                                   | Nine core scalars, five `java.util` collections plus `entry`, Java nullability alignment, and invariant mutable generics with `borrow` covariance.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                             |
| **BIP013** | [Iterator support and `for` loops](04-implemented/bip013_iterators.md)                                                                                           | 2026-11-19 | `RM009`                                   | `for x in xs then (...)` over arrays, `Iterable`s, `Iterator`s and Babble iterables, with `break [expr]` and `continue`.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                       |
| **BIP017** | [Higher-order function effects (`fn calling f`)](04-implemented/bip017_higher-order-function-effects.md)                                                         | 2026-11-19 | `RM009`                                   | `fn calling f` forwards a callback's effects through higher-order functions, across modules, interfaces and function values.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   |
| **BIP019** | [Refactoring Babble axioms](04-implemented/bip019_refactoring-axioms.md)                                                                                         | 2026-11-20 | —                                         | Every built-in assumption moved into `src/main/java/org/babblelang/axioms/`, with structured `axiom` syntax and a bytecode effect analyzer on by default.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                      |
| **BIP020** | [Array types](04-implemented/bip020_array-types.md)                                                                                                              | 2026-11-21 | —                                         | `array of T` over plain JVM arrays, and compiled classes that extend `java.lang.Object`.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                       |
| **BIP021** | [Optional, variable, generic and overloaded arguments](04-implemented/bip021_optional-variadic-overloaded-arguments.md)                                          | 2026-11-21 | —                                         | Optional, named and keyword-only arguments, Java varargs, generic functions, `xs: T...` and `...e` spread, and closed `overload` sets.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |
| **BIP022** | [Intersection types](04-implemented/bip022_intersection-types.md)                                                                                                | 2026-11-21 | `RM011`                                   | `A & B` over interfaces, with narrowing, overload meets and Java multi-bound type variables.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   |
| **BIP023** | [Type aliases](04-implemented/bip023_type-aliases.md)                                                                                                            | 2026-11-21 | —                                         | Transparent, generic `def Name = type T` aliases.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                              |
| **BIP024** | [Self tail calls](04-implemented/bip024_tail-calls.md)                                                                                                           | 2026-11-22 | —                                         | Self tail calls in constant stack space, and `forever` to acknowledge code that never ends (`forever (...)` since `BIP048-D10`).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                               |
| **BIP025** | [Compiling Babble to WebAssembly](04-implemented/bip025_compile-to-wasm.md)                                                                                      | 2026-11-22 | `RM018`                                   | Whole-program compilation to WebAssembly 3.0 (WasmGC) for Node.js and browsers, passing every portable `.batest.md` case at `-O1` and `-O2` and rendering Argon byte for byte.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                 |
| **BIP028** | [Exception handling (`try`, `catch`, `finally`)](04-implemented/bip028_exception-handling.md)                                                                    | 2026-11-23 | —                                         | Expression-oriented `try`/`catch`/`finally`/`throw`, a core `exception` type, and direct JVM exception propagation.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                            |
| **BIP029** | [`.batest.md` v2 format and unified IR golden testing](04-implemented/bip029_batest-v2-and-ir-goldens.md)                                                        | 2026-11-23 | —                                         | The Markdown-based test format, with canonical `HIR` and `wat` golden assertions (`MIR` retired by `BIP039`), `babble equivalent` blocks (`BIP029-I6`) that compare a case's optimized `HIR` with a hand-written Babble program, and backend-scoped outcome blocks (`backend:jvm` / `backend:wasm`) for known JVM / WebAssembly divergences.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   |
| **BIP030** | [Axiom nullability and inferred effects](04-implemented/bip030_axiom-nullability-and-inferred-effects.md)                                                        | 2026-11-23 | —                                         | `class notnull` and `T!` in axioms, so curated nullness no longer hides inferred effects.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                      |
| **BIP031** | [First-class ranges (`range`), modulo (`mod`) and integer division (`//`)](04-implemented/bip031_ranges.md)                                                      | 2026-11-24 | `RM019`                                   | Covariant `range of T` (`lo..hi`, `lo..<hi`), stepped/reversed progressions, floored `mod` and `//`/`//=`, `@TERMINATING` certification, allocation-free counted `for` loops, E-graph laws, and `-O1`/`-O2`/Wasm 3.0 lowering.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                 |
| **BIP034** | [Immutable `def` and mutable `var` bindings](04-implemented/bip034_immutable-def-and-mutable-var.md)                                                             | 2026-11-25 | —                                         | Non-reassignable `def` and explicit `var`, which make top-level reads pure, let closures capture by value, and allow `ACC_FINAL` fields.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                       |
| **BIP038** | [Pattern matching (`match`)](04-implemented/bip038_pattern-matching.md)                                                                                          | 2026-11-25 | `RM024`                                   | Expression-oriented `match x case <pattern> [if <guard>] then (...) else (...)` with explicit `def` bindings, value/relational/range/`in` patterns and `x in c` / `x not in c` operators, Babble & Java `record` and `list`/`array` destructuring, Maranget compile-time exhaustiveness & reachability, effect/ownership/`SCP` integration, JVM jump tables, `-O1` folding/SROA, `-O2` SCCP folding, and Wasm `br_table`.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                      |
| **BIP040** | [Constructors (`init`)](04-implemented/bip040_constructors.md)                                                                                                   | 2026-11-27 | —                                         | Dedicated `init` constructor clauses (`[private] init [effects] [(params) ->] ( body )`), declarative `class`/`record`/`object` bodies, uninitialized `def`/`var` fields, closed `BIP021` constructor overloading, `this(...)` delegation with pre-delegation locals, static `FieldInitAnalysis` definite/single-assignment checking, pure-by-default `BIP016`/`BIP017` constructor effects, direct JVM `<init>` with `ACC_FINAL` on all `def` fields, and WasmGC local-staged immutable `(field T)` lowering (`BIP040-I1`–`I5`).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                              |
| **BIP041** | [`-crib`: fast isolated HTTP `.batest.md` runner](04-implemented/bip041_crib-server.md)                                                                          | 2026-11-27 | —                                         | Loopback HTTP server (`babble-crib` standalone JAR since `BIP055-I2`, `POST /crib?<options>`, `GET /health`, `POST /recycle`, zero new Maven deps via `jdk.httpserver`) running `.batest.md` payloads across `interpret`, `-O0`, `-O1`, `-O2`, optional `wasm-O1`/`wasm-O2`, and opt-in `babblebabble`, plus JDWP fast coverage probes (`BIP041-I5`) and suite-baseline exact branch credit (`probeBaseline=` + `--root`, fingerprinted cache cleared on `/recycle`, `BIP041-I6`).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                             |
| **BIP042** | [E-Graph pipeline & algebraic loop rewrites](04-implemented/bip042_egraph-pipeline-rewrites.md)                                                                  | 2026-11-27 | `RM015`                                   | Completed `BIP014-I5` Half B (`O12`) independently of a standard library via Lift → Saturate → Extract → Lower over `org.babblelang.ir.egraph` (`injective`/`monotone` `AlgebraicRules`, cross-statement `HirAeGraphPass` cancellation, 11-op `PIPE_*` E-node dialect, monotonic selectivity-weighted `EGraph.CostModel`, declarative `PipelineRules` `R1`–`R8`, and `PipelineRewritePass` at `-O2` for JVM and WebAssembly 3.0); `BIP042-Q11` (`std/func` lifting) subsequently landed in `BIP051-I3` (`BIP042-I1`–`I4`).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                     |
| **BIP043** | [Verified structured parallelism (`Send`, `Sync`, `threadsafe`, `parallel`, `std/parallel`)](04-implemented/bip043_parallelism.md)                               | 2026-11-28 | Implemented (`BIP043-I1`–`I6`, `RM042`)   | Thread-safe `Interpreter` (`BIP043-I1`), then structured data & task parallelism over `BIP053`'s 2×3 capability grid (`const shared` automatically `Sync`, auto-derived `Send`/`Sync`, pure-by-default `threadsafe`, scoped `unique` borrowing & disjoint in-place mutation, `parallel (...)`, `std/parallel`, adaptive `PlatformRuntime` chunking, sequential Wasm 3.0 lowering, Lean 4 DRF proofs in `BIP046-I4`).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                           |
| **BIP048** | [`literally` optimization guard](04-implemented/bip048_literally-optimization-guard.md)                                                                          | 2026-11-29 | `RM026`                                   | Expression-level `literally ( ... )` optimization barrier (`LITERALLY NL* block`, pure `SLL`, aligning `forever` to `FOREVER NL* block`) that preserves its body at exact `-O0` HIR under `-O1`/`-O2`, acts as an opaque, DCE/CSE/LICM-immune value boundary to surrounding code with a strict outer-constant wall, remains transparent to `BIP008` types and `BIP016` effects, prints as `(literally ...)` in canonical HIR goldens, and lowers with zero runtime overhead to `Interpreter`, JVM bytecode, and WebAssembly 3.0.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                               |
| **BIP051** | [Standard library (`std/...`) and module search path (`babble.path`)](04-implemented/bip051_standard-library.md)                                                 | 2026-11-30 | `RM031`                                   | Small, self-contained, strictly acyclic 4-layer standard library across 11 modules (`std/atoms`, `std/math`, `std/text`, `std/collections`, `std/func`, `std/ffi` with `c`/`jvm`/`js`/`wasi`, `std/sys`, `std/time`, `std/io`, `std/net`, `std/parallel` in `BIP043`) with prerequisite native C/Java bitwise operators (`BIP051-I0`), Perceus + ORC cycle-GC native readiness (`BIP050`), static compile-time target-overlay resolution (`*.jvm.ba`/`*.wasm.ba`/`*.native.ba`/…), `babble.path` (`-I`) override & user `.ba` fallback, contextual `io` keyword, bit-exact `fdlibm` `std/math`, closed enum-pattern error kinds, acyclic pure-Babble Wasm/Native collections, `StdContractTestCase` parity checks, and `BIP042` `std/func` pipeline fusion (`BIP051-I0`–`I6`).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                 |
| **BIP052** | [Unified `CallContract`, capture-carrying origins, and formal effect-checker architecture](04-implemented/bip052_unified-call-contract-and-effect-checker.md)    | 2026-11-30 | `RM032`                                   | Rebuilt Babble's intra-procedural effect and ownership checker around one AST-free, reflection-free `CallContract` semilattice (`SlotMode` adopted across `CallableSummary`/`JavaCallProfile`, `ReturnRecipe`, `CallbackClause`) and single 8-step `CallTransfer.apply(...)` + `CallbackTransfer`, per-capture `CaptureInfo` (`List<CapturedSlot>`) on `Reachability.Origin` (retiring `boundMethodReceivers` and requiring `mut` at bound `mut` method selection), `curated.ba` Java SAM callback axioms, lifetime-separated `EffectFlowState` + `EffectEscapeRules` (retiring `CallEffectAnalyzer`, `JavaCallResultOrigins`, `StoredValueEscapes`, and `BranchValueJoins`), strict $\top$-default on unknown/union callables, and Tier 3 property tests of 8 formal soundness laws (`BIP052-I1`–`I6`, after `BIP036-I1`).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                    |
| **BIP053** | [Sound Babble core: 2×3 reference capabilities, `AliasHeap`, and canonical `TypedTree`](04-implemented/bip053_unified-capabilities-alias-heap-and-typed-tree.md) | 2026-12-01 | `RM036`                                   | Made Babble's own type and effect system sound in isolation: canonical AST-free structured `TypedTree` unifying all five front-end analyzers and `HirBuilder` (`BIP053-I1`), §6.4 transitive AST removal + backward `Liveness` + finite-height `AliasHeap` points-to/region graph with sound strong field updates (`BIP053-I2`, retiring `Reachability.java`), and the unified 2×3 `{const, mut} × {unique, borrowed, shared}` capability grid with optional `borrowed`/`const` keywords, `BorrowLiveness`, `AliasHeap`-gated `freeze`, and type-side capability words (`BIP053-I3`, retiring `frozen`, `Type.Frozen`, `Bridge 3`, `readOnlyNarrowedNodes`, and pre-name `paramModifier`).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                     |
| **BIP055** | [Multi-module Maven split and `babble-maven-plugin`](04-implemented/bip055_multi-module-maven-and-babble-plugin.md)                                              | 2026-12-03 | `RM033`                                   | Split Babble into an 8-module Maven reactor (`babble-runtime` with `java.base`-only `module-info.java`, `babble-core` with `ServiceLoader` backend SPIs, `babble-backend-jvm`, `babble-backend-wasm`, `babble-cli`, standalone `babble-crib`, `babble-maven-plugin`, `babble-tests`), built `babble-maven-plugin` (`compile`, `test-compile`, `package-jar`, `compile-wasm`, `format`, `format-check`) with Phase A fingerprinted skips/pruning and Phase B per-module reverse-dependency incremental recompilation (`BIP055-I5`), and dogfooded it in standalone `examples/raytracer/pom.xml` and `examples/babblebabble/pom.xml` (`BIP055-I1`–`I5`, amending `BIP006`, `BIP018`, `BIP035`, `BIP041`).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                        |
| **BIP056** | [Enumerations (`enum`)](04-implemented/bip056_enums.md)                                                                                                          | 2026-12-06 | `RM037`                                   | First-class closed nominal `enum` declarations — symbolic (`enum (...)`) and value-backed (`enum of T (...)` for exact-equality `BIP053-I3` `const shared` types including heterogeneous unions & `record`s, disallowing `float`/`double`, no `: type` on constants, distinct values, aliases `def ALIAS = CANONICAL`), methods, `implements` (including field satisfaction), `static (...)`, declaration-order total ordering with portable discrete `EnumRange` (`E.A..E.B`, `.step`, `for`, `match` range arms) and smart `ValueOrder` lowering, exhaustive `BIP038` `match`, real JVM `java.lang.Enum` + `TABLESWITCH`, WasmGC struct singletons + `br_table`, `-O1`/`-O2` bounds/E-graph opts, and `std/` `*ErrorKind` + `babblebabble` (all 12 tag families) + `raytracer` (`Axis`, `SceneId`) dogfooding (`BIP056-I1`–`I5`).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                            |
| **BIP057** | [Cranelift-style acyclic e-graph (`AEGraph`) for unified structured `HIR`](04-implemented/bip057_cranelift-style-acyclic-egraph.md)                              | 2026-12-05 | —                                         | Replaces `BIP039-I4`'s GVN-plus-side-map `HirAeGraphPass` and `-O1`'s `HirEGraphCodec`/`tryNonDroppingIdentity` with a true Cranelift-style acyclic e-graph (`org.babblelang.ir.egraph.AeGraph`) sharing `ENode`, `EGraphView`, `ENodeConstFolder`, `AlgebraicRules`, `BitwiseRules`, and `ConversionRules` with cyclic `EGraph`: immutable downward-only equivalence arena, `O(1)`/`O(delta)` `ScopedHashMap` dominator GVN, epoch-keyed GVN store-to-load forwarding, scoped branch equality propagation, and dominator-aware memoized cost-based extraction with lazy `$cseN` materialization (`BIP057-I1`–`BIP057-I4`, `BIP057-D1`–`BIP057-D6`).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                           |
| **BIP059** | [Tuple types & variadic type parameter packs (arbitrary-arity polymorphism)](04-implemented/bip059_tuples-and-variadic-type-packs.md)                            | 2026-12-06 | Implemented (`BIP059-I0`–`I7`)            | First-class structural `tuple of (...)` product types (`t.get(i)` literal-narrowed / dynamic-union, `t.size()`, `Iterable`, lexicographic `Comparable`, reified-on-elements `is`/`as`, `BIP038` `case is tuple(...)` destructuring & product exhaustiveness, `tuple(...)` `toString()`) paired with capability-free `BIP053-D11` variadic type parameter packs (`Args...` / `Args...: Bound`, trailing in `fn (...)`, arbitrary splices in `tuple of (...)`, generic `class`/`record`/`interface`/`type` packs); zero-monomorphization lowering across `Interpreter`, `HIR`, JVM, WebAssembly 3.0, and `babblebabble`; generic-callback capability-transfer inference fixes; and arbitrary-arity pure-only `memo`, `memoFix`, `Memo`, `MemoFix`, `compose`, and `partial` in `std/func.ba`.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                    |
| **BIP060** | [`babble-zstd`: pure-Babble Zstandard (RFC 8878) compression module](04-implemented/bip060_babble-zstd.md)                                                       | 2026-12-06 | Implemented (`BIP060-I1`–`I8`)            | Standalone Maven module `babble-zstd/` (`org.babblelang:babble-zstd`, built with `babble-maven-plugin`) implementing full RFC 8878 Zstandard decoding & encoding (levels `1..19` across `FAST`..`LAZY2`, 8 MiB window cap, raw & `0xEC30A437` formatted dictionaries, concatenated & skippable frames, internal XXH64 checksums, zero-alloc backpressure `step()` + allocating `feed`/`write`/`flush`/`finish` streaming) in 100% pure `wasm-bare`-clean Babble using `BIP056` enums, plus a `babble-runtime`-only Java facade (`Launcher.open`), standalone `babble-zstd-cli.jar`, Wasm 3.0 parity, and continuous `libzstd` differential fuzzing via test-only `zstd-jni`.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   |
| **BIP061** | [Profile-guided SROA, cross-module inlining, and JVM codegen optimizations](04-implemented/bip061_profile-guided-sroa-inlining-and-jvm-codegen.md)               | 2026-12-06 | Implemented (`BIP061-I1`–`BIP061-I7`)     | Profile-driven compiler and runtime optimizations discovered on `examples/raytracer` (`-O0` vs. `-O2`) that are orthogonal to — and in `BIP061-I1` unblock — `BIP057`: retiring stale `checkedType` on static `def`/`var`/`assign` bindings and adding SROA `classRef` forwarding (`BIP061-I1`), shrinking hot methods below HotSpot C2's 325-byte `FreqInlineSize` cliff (`InlinePass` trivial-arg substitution, `definitelyDefined` `Classes.member` elision, `static final` immutable class methods, `ExprMeta.nonNull` `Receivers.requireScope` elision, dead `closure()`/`recurseTarget`/`this`-cast cleanup; `BIP061-I2`), nominal JVM descriptors on compiled fields, `$spec` methods, and `bm$` bridges with natural binder-free all-reference `$spec` (`BIP061-I3`), cross-module inlining of detached external `RecordNew` and tiny `final`-class receiver-local `mut` methods + `$new` default `cacheNameReads` + capture-free `BabbleClass` caching (`BIP061-I4`), IEEE-754 scalar FP comparisons across `Interpreter`, JVM (`dcmpl`/`dcmpg`), and Wasm 3.0 (`f64.*`) (`BIP061-I5`), indexed `for`-over-`list` + direct `instanceof` + `BabbleCompiledObject` interface replacing `BabbleObjects` `MethodHandle` hooks (`BIP061-I6`), and automatic `$u0` unboxed-record interface/method bridges on JVM + Wasm 3.0 (`BIP061-I7`). |
| **BIP062** | [Unified diagnostics, source spans, stack traces & debug information](04-implemented/bip062_diagnostics-stack-traces-and-debug-info.md)                          | 2026-12-06 | Implemented (`BIP062-I1`–`I8` all landed) | Unifies and supersedes archived `BIP049` and `BIP058` on the post-`BIP055` 8-module architecture: `java.base`-only `org.babblelang.common.{SourceSpan, BabbleFrame, DebugIndex}` with per-module `<scriptClass>.debug` sidecars (`CompileManifest`-compatible); full debug default in-memory vs. Release default in AOT; structured cross-module multi-span `Diagnostic` & Rust-style `DiagnosticRenderer` (`--error-format=rich\|plain\|json`, TTY ANSI) + ~100 semantic error codes with CI-doctested `--explain <CODE>`; rich fail-fast syntax diagnostics & per-pass multi-error accumulation; demangled multi-frame `BabbleStackTrace` with O(1) TCO parity across `Interpreter`, JVM (`InlineSite` + SMAP + LVT), Wasm 3.0 (release func `name` + `-dbg` full `name`/Source Map v3 `.wasm.map` + cold `babble:env.captureStack` + `siteId` spans), standalone AOT `Launcher` (`RuntimeDiagnosticFormat`), and `WASM_BARE`-clean `babblebabble/diagnostic.ba`; plus `.batest.md` `diagnostic` & `stacktrace` goldens (`RM039`).                                                                                                                                                                                                                                                                                                           |

>>>>>>> d434f8f (BIP043: verified structured parallelism, thread-safe interpreter, Send/Sync, @THREADSAFE, parallel (...), and std/parallel)

### Reference / Informational (`05-reference/`)

|    BIP     |                                                           Title                                                            |    Date    |                   Status                    |                                                                                                                                                                                                                                   Summary                                                                                                                                                                                                                                    |
|------------|----------------------------------------------------------------------------------------------------------------------------|------------|---------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP044** | [Babble hierarchies — data types, reference capabilities, and function effects](05-reference/bip044_babble-hierarchies.md) | 2026-11-28 | Active (Reference)                          | Authoritative conceptual map and terminology guide unifying Babble's three static hierarchies (Data Types, Reference Capabilities, Function Effects), Layer 1 internals vs. Layer 2 syntax, variance, `ModalKindTable` mode crossing, cross-hierarchy bridges, conceptual seams, and how draft `BIP043` extends all three without adding a fourth.                                                                                                                           |
| **BIP045** | [The Optimization Zoo](05-reference/bip045_the-optimization-zoo.md)                                                        | 2026-11-28 | Active (Reference; `BIP045-I1` implemented) | Complete Babble-level field guide to all 52 currently implemented optimizations across 9 enclosures (plus 2 showcases) spanning the HIR Nanopass optimizer (`-O1`, `-O2`), `BIP047` scalar bounds CVRP, E-graph algebraic & pipeline rewrites, `record` SROA & FBIP reuse, lowering, JVM & WebAssembly 3.0 backends, and `babblec` AOT tree-shaking, each backed by a live `babble-tests/src/test/batest/zoo/` spec with Before/After Babble pairs and soundness boundaries. |

### Archived (`06-archived/`)

Historical records kept for context (superseded specs, completed one-off refactorings/migrations, or early designs rewritten by newer canonical BIPs). Skip during day-to-day work; consult `05-reference/` and `04-implemented/` for current design truth.

|    BIP     |                                                                    Title                                                                     |    Date    |             Landed in              |                                                                                                                                                                                    Summary                                                                                                                                                                                     |
|------------|----------------------------------------------------------------------------------------------------------------------------------------------|------------|------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP001** | [Compiling Babble to JVM bytecode](06-archived/bip001_bytecode-compiler.md)                                                                  | 2026-10-11 | `RM001`, `RM003`                   | The ASM compiler, then typed unboxed code and static dispatch, and JVM interfaces. Its CLI landed as `BIP006-I4`–`I6`; the Maven plugin is specified in `BIP055` (`RM033`).                                                                                                                                                                                                    |
| **BIP003** | [The type system](06-archived/bip003_type-system.md)                                                                                         | 2026-10-24 | —                                  | Superseded by `BIP008` (`archived` in graph), except the runtime checks of `BIP003-D9` at `as` casts and Java boundaries. Structural object types (§6) are in the backlog.                                                                                                                                                                                                     |
| **BIP007** | [Function effects and algebraic properties](06-archived/bip007_effects.md)                                                                   | 2026-11-14 | `RM002`, `RM007`                   | Inferred and checked effects (`pure`, `nothrow`, …) and algebraic properties (`idempotent`, `associative`, …), `axiom` contracts, `unique`/`frozen` ownership, `@TERMINATING`, and axiom fuzzing. `threadsafe` (§10) is specified in `BIP043` (`RM042`).                                                                                                                       |
| **BIP009** | [Systematic interpreter and compiler test coverage](06-archived/bip009_test-coverage.md)                                                     | 2026-11-17 | —                                  | Differential specifications run in every mode, behind a JaCoCo coverage gate (`-Pbatest`). `BIP029` redesigned the format.                                                                                                                                                                                                                                                     |
| **BIP010** | [Simplify and refactor the type checker](06-archived/bip010_type-checker-simplification.md)                                                  | 2026-11-18 | `RM004`                            | Split `TypeChecker` into focused collaborators (`TypeAlgebra`, `CallSolver`, `SlotInference`, …), from 6,828 to 2,154 lines, with no change in behavior.                                                                                                                                                                                                                       |
| **BIP012** | [Babble grammar improvements](06-archived/bip012_grammar-improvements.md)                                                                    | 2026-11-19 | `RM006`                            | A predicate-free LL(1)/LL(2) grammar (`fn`, `of` generics, `record`) parsed in pure `SLL`.                                                                                                                                                                                                                                                                                     |
| **BIP014** | [Compiler optimization passes](06-archived/bip014_optimization-passes.md)                                                                    | 2026-11-19 | `RM010`, `RM012`, `RM013`, `RM015` | Typed `HIR` and `-O1` Nanopass optimizer (`RM010`), e-graph core (`RM012`), `record` SROA/FBIP (`RM013`), unified structured `HIR` `-O2` (`BIP039`), and `O12` E-graph pipeline & algebraic loop rewrites (`RM015` / [BIP042](04-implemented/bip042_egraph-pipeline-rewrites.md)).                                                                                             |
| **BIP016** | [Consolidating effect annotations](06-archived/bip016_consolidating-effect-annotations.md)                                                   | 2026-11-19 | `RM008`                            | Pure-by-default effects with a small opt-out vocabulary (`io`, `volatile`, `mut`, `shared`, `unique`), and return-through-borrow.                                                                                                                                                                                                                                              |
| **BIP027** | [Tackling complexity in the compiler](06-archived/bip027_tackling-complexity-in-the-compiler.md)                                             | 2026-11-22 | `RM012`                            | Broke up the compiler's monoliths under 2,000-line ceilings and rebuilt effect, algebraic and termination analysis on a shared e-graph.                                                                                                                                                                                                                                        |
| **BIP037** | [Babble test hygiene](06-archived/bip037_babble-test-hygiene.md)                                                                             | 2026-11-26 | —                                  | Consolidates testing guidelines into `babble-tests/src/test/AGENTS.md`, retires `src/test/babble/` and `ScriptTestCase` in favor of `.batest.md`, consolidates `org.babblelang.compiler` tests into 2 JVM-internal classes with behavioral/IR coverage in `babble-tests/src/test/batest/`, and extends `FormatterTestCase` to `.batest.md`.                                    |
| **BIP039** | [MIR deorbitation](06-archived/bip039_mir-deorbitation.md)                                                                                   | 2026-11-26 | —                                  | Unified `HIR` and `MIR` into a single enriched structured `HIR` (`IrEffect`/`AliasClass`, `Narrow`, `Convert`/`Widen`, `HirLiveness`, `HirPredicateReorder`, full `HirLicm`/`HirDce`, `HirSccp`, dominator-scoped `HirAeGraph`, `HirSlotAllocator`, statement-position `valueNeeded`), unlocked `-O2` for WebAssembly 3.0, and retired all 29 legacy MIR files + `IrTier.MIR`. |
| **BIP049** | [Stack traces, debug information, diagnostics & deterministic obfuscation](06-archived/bip049_debug-info-stack-traces-and-diagnostics.md)    | 2026-11-30 | —                                  | Superseded as a whole by [BIP062](04-implemented/bip062_diagnostics-stack-traces-and-debug-info.md), which unifies stack traces, `InlineSite`/SMAP, JVM LVT, and Wasm debug info with `BIP058` diagnostics and settles `BIP049-Q1`, `Q3`, `Q4`, `Q5`. Stretch deterministic `-obfuscate` / `-deobfuscate` (§7) is preserved in the [backlog](#backlog-awaiting-a-bip).         |
| **BIP058** | [Rich compiler & runtime diagnostics, source spans, error codes & `babblebabble` parity](06-archived/bip058_diagnostics-and-source-spans.md) | 2026-12-05 | —                                  | Superseded as a whole by [BIP062](04-implemented/bip062_diagnostics-stack-traces-and-debug-info.md), which merges `BIP058`'s full diagnostics, source spans, error codes, `--explain`, `babblebabble` parity, and `.batest.md` `diagnostic` goldens into one unified specification alongside stack traces and JVM/Wasm debug info.                                             |

## BIP relationship graph

Dependencies are transitively reduced to direct prerequisites so the graph stays readable; every arrow points from the newer or downstream proposal to the proposal it builds on, amends, or supersedes. See [Relationship graph conventions](#relationship-graph-conventions) for the full node, color, and arrow rules when updating this diagram.

- **Colors:** **Green** — fully implemented; **Yellow** — partially implemented; **Red** — decided; **Dashed red** — draft (open questions); **Grey** — archived (`06-archived/`); **Blue** (pill) — active reference / informational.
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
    BIP057["BIP057\nCranelift-style AEGraph"]
    BIP058["BIP058\nDiagnostics & source spans"]
    BIP059["BIP059\nTuples & variadic type packs"]
    BIP060["BIP060\nbabble-zstd (RFC 8878)"]
    BIP061["BIP061\nProfile-guided SROA & codegen"]
    BIP062["BIP062\nDiagnostics, traces & debug"]
    BIP063["BIP063\nJVM C2-aware HIR inlining"]
    BIP064["BIP064\nZstd HIR & JVM optimizations"]
    BIP065["BIP065\nIdiomatic JVM bytecode"]

    %% Supersedes
    BIP008 ==>|supersedes| BIP003
    BIP062 ==>|supersedes| BIP049
    BIP062 ==>|supersedes| BIP058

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
    BIP051 -.->|amends| BIP042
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
    BIP056 -.->|amends| BIP031
    BIP056 -.->|amends| BIP038
    BIP056 -.->|amends| BIP051
    BIP057 -.->|amends| BIP027
    BIP057 -.->|amends| BIP039
    BIP057 -.->|amends| BIP042
    BIP058 -.->|amends| BIP029
    BIP058 -.->|amends| BIP035
    BIP058 -.->|amends| BIP049
    BIP059 -.->|amends| BIP021
    BIP059 -.->|amends| BIP035
    BIP059 -.->|amends| BIP038
    BIP059 -.->|amends| BIP051
    BIP061 -.->|amends| BIP001
    BIP061 -.->|amends| BIP013
    BIP061 -.->|amends| BIP014
    BIP061 -.->|amends| BIP020
    BIP061 -.->|amends| BIP039
    BIP062 -.->|amends| BIP006
    BIP062 -.->|amends| BIP025
    BIP062 -.->|amends| BIP029
    BIP062 -.->|amends| BIP035
    BIP063 -.->|amends| BIP014
    BIP063 -.->|amends| BIP039
    BIP064 -.->|amends| BIP001
    BIP064 -.->|amends| BIP014
    BIP064 -.->|amends| BIP019
    BIP064 -.->|amends| BIP020
    BIP064 -.->|amends| BIP025
    BIP064 -.->|amends| BIP028
    BIP064 -.->|amends| BIP039
    BIP064 -.->|amends| BIP061
    BIP065 -.->|amends| BIP001
    BIP065 -.->|amends| BIP006
    BIP065 -.->|amends| BIP018
    BIP065 -.->|amends| BIP020
    BIP065 -.->|amends| BIP021
    BIP065 -.->|amends| BIP040
    BIP065 -.->|amends| BIP056
    BIP065 -.->|amends| BIP061
    BIP065 -.->|amends| BIP062
    BIP065 -.->|amends| BIP063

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
    BIP033 --> BIP053
    BIP033 --> BIP055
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
    BIP046 --> BIP053
    BIP047 --> BIP042
    BIP047 --> BIP044
    BIP048 --> BIP042
    BIP049 --> BIP041
    BIP049 --> BIP053
    BIP049 --> BIP055
    BIP050 --> BIP055
    BIP050 --> BIP056
    BIP054 --> BIP052
    BIP054 --> BIP053
    BIP051 --> BIP047
    BIP052 --> BIP032
    BIP052 --> BIP044
    BIP055 --> BIP051
    BIP056 --> BIP035
    BIP056 --> BIP052
    BIP056 --> BIP053
    BIP057 --> BIP048
    BIP057 --> BIP051
    BIP057 --> BIP053
    BIP058 --> BIP053
    BIP058 --> BIP055
    BIP059 --> BIP035
    BIP059 --> BIP052
    BIP059 --> BIP053
    BIP060 --> BIP055
    BIP060 --> BIP056
    BIP061 --> BIP048
    BIP061 --> BIP053
    BIP061 --> BIP055
    BIP062 --> BIP041
    BIP062 --> BIP053
    BIP062 --> BIP055
    BIP063 --> BIP060
    BIP063 --> BIP061
    BIP064 --> BIP057
    BIP064 --> BIP062
    BIP064 --> BIP063
    BIP065 --> BIP064

    %% Status color classes
    classDef implemented fill:#d4edda,stroke:#2e7d32,stroke-width:1.5px,color:#1b4332
    classDef partial fill:#fff3cd,stroke:#c69500,stroke-width:1.5px,color:#533f03
    classDef decided fill:#f8d7da,stroke:#c62828,stroke-width:1.5px,color:#6b111a
    classDef draft fill:#fdecef,stroke:#c62828,stroke-width:1.5px,stroke-dasharray:5 3,color:#6b111a
    classDef archived fill:#e2e3e5,stroke:#6c757d,stroke-width:1.5px,color:#383d41
    classDef reference fill:#d6e9f8,stroke:#1565c0,stroke-width:1.5px,color:#0d3c61
    class BIP002,BIP004,BIP005,BIP006,BIP008,BIP011,BIP013,BIP017,BIP019,BIP020,BIP021,BIP022,BIP023,BIP024,BIP025,BIP028,BIP029,BIP030,BIP031,BIP034,BIP038,BIP040,BIP041,BIP042,BIP043,BIP048,BIP051,BIP052,BIP053,BIP055,BIP056,BIP057,BIP059,BIP060,BIP061,BIP062 implemented
    class BIP026,BIP032,BIP035,BIP036,BIP046,BIP047,BIP064 partial
    class BIP018,BIP033,BIP063,BIP065 decided
    class BIP015,BIP050,BIP054 draft
    class BIP001,BIP003,BIP007,BIP009,BIP010,BIP012,BIP014,BIP016,BIP027,BIP037,BIP039,BIP049,BIP058 archived
    class BIP044,BIP045 reference

    %% Clickable links
    click BIP001 "06-archived/bip001_bytecode-compiler.md"
    click BIP002 "04-implemented/bip002_object-model.md"
    click BIP003 "06-archived/bip003_type-system.md"
    click BIP004 "04-implemented/bip004_repl.md"
    click BIP005 "04-implemented/bip005_modules.md"
    click BIP006 "04-implemented/bip006_module-sources-and-aot.md"
    click BIP007 "06-archived/bip007_effects.md"
    click BIP008 "04-implemented/bip008_static-typing.md"
    click BIP009 "06-archived/bip009_test-coverage.md"
    click BIP010 "06-archived/bip010_type-checker-simplification.md"
    click BIP011 "04-implemented/bip011_core-types.md"
    click BIP012 "06-archived/bip012_grammar-improvements.md"
    click BIP013 "04-implemented/bip013_iterators.md"
    click BIP014 "06-archived/bip014_optimization-passes.md"
    click BIP015 "01-drafts/bip015_ast-in-the-front-end.md"
    click BIP016 "06-archived/bip016_consolidating-effect-annotations.md"
    click BIP017 "04-implemented/bip017_higher-order-function-effects.md"
    click BIP018 "02-decided/bip018_tracking-java-improvements.md"
    click BIP019 "04-implemented/bip019_refactoring-axioms.md"
    click BIP020 "04-implemented/bip020_array-types.md"
    click BIP021 "04-implemented/bip021_optional-variadic-overloaded-arguments.md"
    click BIP022 "04-implemented/bip022_intersection-types.md"
    click BIP023 "04-implemented/bip023_type-aliases.md"
    click BIP024 "04-implemented/bip024_tail-calls.md"
    click BIP025 "04-implemented/bip025_compile-to-wasm.md"
    click BIP026 "03-in-progress/bip026_multiline-strings-and-string-templates.md"
    click BIP027 "06-archived/bip027_tackling-complexity-in-the-compiler.md"
    click BIP028 "04-implemented/bip028_exception-handling.md"
    click BIP029 "04-implemented/bip029_batest-v2-and-ir-goldens.md"
    click BIP030 "04-implemented/bip030_axiom-nullability-and-inferred-effects.md"
    click BIP031 "04-implemented/bip031_ranges.md"
    click BIP032 "03-in-progress/bip032_the-great-escape.md"
    click BIP033 "02-decided/bip033_tensors.md"
    click BIP034 "04-implemented/bip034_immutable-def-and-mutable-var.md"
    click BIP035 "03-in-progress/bip035_babblebabble.md"
    click BIP036 "03-in-progress/bip036_compiler-simplification-and-god-class-splits.md"
    click BIP037 "06-archived/bip037_babble-test-hygiene.md"
    click BIP038 "04-implemented/bip038_pattern-matching.md"
    click BIP039 "06-archived/bip039_mir-deorbitation.md"
    click BIP040 "04-implemented/bip040_constructors.md"
    click BIP041 "04-implemented/bip041_crib-server.md"
    click BIP042 "04-implemented/bip042_egraph-pipeline-rewrites.md"
    click BIP043 "04-implemented/bip043_parallelism.md"
    click BIP044 "05-reference/bip044_babble-hierarchies.md"
    click BIP045 "05-reference/bip045_the-optimization-zoo.md"
    click BIP046 "03-in-progress/bip046_formal-verification-strategies.md"
    click BIP047 "03-in-progress/bip047_scalar-bounds.md"
    click BIP048 "04-implemented/bip048_literally-optimization-guard.md"
    click BIP049 "06-archived/bip049_debug-info-stack-traces-and-diagnostics.md"
    click BIP050 "01-drafts/bip050_compiling-to-native.md"
    click BIP051 "04-implemented/bip051_standard-library.md"
    click BIP052 "04-implemented/bip052_unified-call-contract-and-effect-checker.md"
    click BIP053 "04-implemented/bip053_unified-capabilities-alias-heap-and-typed-tree.md"
    click BIP054 "01-drafts/bip054_java-interop-on-a-sound-core.md"
    click BIP055 "04-implemented/bip055_multi-module-maven-and-babble-plugin.md"
    click BIP056 "04-implemented/bip056_enums.md"
    click BIP057 "04-implemented/bip057_cranelift-style-acyclic-egraph.md"
    click BIP058 "06-archived/bip058_diagnostics-and-source-spans.md"
    click BIP059 "04-implemented/bip059_tuples-and-variadic-type-packs.md"
    click BIP060 "04-implemented/bip060_babble-zstd.md"
    click BIP061 "04-implemented/bip061_profile-guided-sroa-inlining-and-jvm-codegen.md"
    click BIP062 "04-implemented/bip062_diagnostics-stack-traces-and-debug-info.md"
    click BIP063 "02-decided/bip063_jvm-c2-aware-hir-inlining.md"
    click BIP064 "03-in-progress/bip064_zstd-profile-guided-hir-and-jvm-optimizations.md"
    click BIP065 "02-decided/bip065_idiomatic-jvm-codegen-and-synthetic-cleanup.md"
```

## Milestones done

Each milestone was verified in every execution mode of its time, with a byte-identical render of `examples/raytracer/assets/scene.ppm` (originally `examples/raytracer-argon/scene.ppm` before the ray-tracer unification).

#### RM001 — Typed primitive lowering & static dispatch

Static types drive unboxed locals, fields and closure cells, `$spec` entry points and direct Java dispatch: Argon rendered in 46.1 s instead of 59.3 s. Notes in [BIP001 §19](06-archived/bip001_bytecode-compiler.md#19-design--implementation-notes-rm001--typed-primitive-lowering-and-static-dispatch).

- Spans: `BIP001`, `BIP002`, `BIP003`, `BIP004`, `BIP005`, `BIP008`

#### RM002 — Core effect & `axiom` contract layer

Effect and algebraic-property inference and checking (`BIP007-I1`, `BIP007-D1`–`D4`), entirely in the front end.

- Spans: `BIP007`, `BIP002`, `BIP004`, `BIP005`, `BIP006`, `BIP008`

#### RM003 — JVM interfaces & proxy-free adapters

Babble interfaces compile to real JVM interfaces, compiled classes implement Java interfaces directly, and cached `LambdaMetafactory` adapters replace `Proxy`. Notes in [BIP001 §20](06-archived/bip001_bytecode-compiler.md#20-design--implementation-notes-rm003--jvm-interfaces-java-interface-bridges-and-lambdametafactory-sam-adapters).

- Spans: `BIP001`, `BIP002`, `BIP006`

#### RM004 — Type-checker simplification & modular architecture

`TypeChecker` split into focused collaborators with no change in behavior (`BIP010-I1`–`I6`). Notes in [BIP010 §7](06-archived/bip010_type-checker-simplification.md#7-implementation-notes-rm004).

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

Expression-oriented `match x case <pattern> [if <guard>] then (...) else (...)` (`BIP038-I1`–`I6`), with the `x in c` / `x not in c` membership operators, across `Babble.g4` (pure `SLL`), `Formatter`, `BabbleSession.classify`, `MatchTyper` + AST-free Maranget `MatchExhaustiveness` (`bool`, `T?`, unions, Java `enum`/`sealed`, nested records, `list`/`array` lengths, counterexample witnesses, reachability, redundant `else` warning), `EffectBodyWalker` (`borrowed`/`@UNIQUE`/`frozen`/`nothrow`) & `SizeChangeTermination` structural descent through record destructuring, `Interpreter`, `HirExpr.Match` / `HirPattern`, JVM `MatchEmitter` (`TABLESWITCH`/`LOOKUPSWITCH`/string hash-switch/AOT enum switch-map), `-O1` constant folding & `ScalarReplacePass` SROA on `match RecordNew(...)`, `-O2` constant-branch folding (originally `MirTerminator.Switch` + `SccpPass`, later unified onto `HirSccpPass` by `BIP039`), and WebAssembly 3.0 `WasmMatchEmitter` (`br_table`, `ref.test`, `struct.get`).

- Spans: `BIP038`, `BIP002`, `BIP008`, `BIP012`, `BIP013`, `BIP014`, `BIP016`, `BIP019`, `BIP024`, `BIP025`, `BIP027`, `BIP029`, `BIP031`, `BIP034`, `BIP037`

#### RM015 — E-graph pipeline & algebraic loop rewrites (`BIP042`)

Completed `BIP014-I5` Half B (`O12`) independently of a standard library via [BIP042](04-implemented/bip042_egraph-pipeline-rewrites.md) (`BIP042-I1`–`I4`): shared `EGraph` `injective`/`monotone` algebraic comparison rules (`-O1`/`-O2` + `AlgebraicVerifier`), dominator-scoped cross-statement `UnaryCallOrigin` cancellation in `HirAeGraphPass`, Java `axiom` algebraic trait propagation in `EffectChecker.recordAllCallEffects`, the 11-op `PIPE_*` E-node dialect, monotonic selectivity-weighted `PipelineRules.costModel()`, declarative `PipelineRules` (`R1`–`R8`), and `PipelineRewritePass` (`HirPipelineLifter`, `HirPipelineAnalysis`, `HirPipelineLowerer`) at `-O2` across both JVM bytecode and WebAssembly 3.0 (6.0× faster than `-O1` and 11.4× faster than `-O0` on the fused `pipeline` benchmark, zero intermediate `ArrayList` allocations), unlocking `BIP018-P1` (`RM040`).

- Spans: `BIP042`, `BIP014`, `BIP007`, `BIP011`, `BIP013`, `BIP016`, `BIP017`, `BIP025`, `BIP027`, `BIP029`, `BIP031`, `BIP034`, `BIP039`

#### RM039 — Unified diagnostics, source spans, stack traces & debug info (`BIP062`)

Delivered [BIP062](04-implemented/bip062_diagnostics-stack-traces-and-debug-info.md) (`BIP062-D1`–`D16` settled; `BIP062-I1`–`I8` all landed, unifying and superseding archived [BIP049](06-archived/bip049_debug-info-stack-traces-and-diagnostics.md) and [BIP058](06-archived/bip058_diagnostics-and-source-spans.md)):
- `BIP062-I1`: `java.base`-only `org.babblelang.common.{SourceSpan, BabbleFrame, DebugIndex}` (per-module `<scriptClass>.debug` sidecars compatible with `CompileManifest`), `BabbleStackTrace`, standalone AOT `RuntimeDiagnosticFormat` in `Launcher`, `org.babblelang.diagnostics.*` (`Diagnostic`, `DiagnosticCode`, `DiagnosticRenderer`, `DiagnosticCollector`, `ExplainLoader`, `Levenshtein`, `SourceLookup`), and CLI/REPL/Maven flags (`--error-format=rich|plain|json`, `--color=auto|always|never`, `--max-errors=N`, `--explain <CODE>`, `-Dbabble.stackTrace=babble|none|full`).
- `BIP062-I2`: `SyntaxDiagnostics` (friendly tokens, expected-token hints, unclosed-delimiter secondary spans, common-mistake helps), full file-carrying `SourceSpan` propagation + cross-module declaration spans (`TypedModuleSummary`), per-pass multi-error semantic accumulation (`BlockScopes` → `TypeChecks` → `TypeChecker` + `EffectChecker`), and `DiagnosticHints` (Levenshtein typo suggestions & provenance).
- `BIP062-I3`: `InterpreterFrames` O(1) TCO call-frame & `currentSourceName()` parity, HIR `ExprMeta(SourceSpan, InlineSite)`, closure symbol-prefixed JVM names, and `InlineMetaRewriter` in `InlinePass` / `CrossModuleInlineExporter`.
- `BIP062-I4`: `JvmDebugEmitter` (Release cross-module `callSiteLine`; dev/`-dbg` JSR-45 SMAP + per-module `<scriptClass>.debug` spans & `[inlined]` frame reconstruction) and `JvmLocalVarEmitter` (non-overlapping `LocalVariableTable` synced with `HirSlotAllocator`); full debug default in-memory vs. Release default in AOT.
- `BIP062-I5`: Wasm 3.0 Release `name` subsection `1` vs. `-dbg` full `name` subsections, zero-dependency Base64-VLQ `.wasm.map` (`sourcesContent` default + `--no-embed-sources`) + `sourceMappingURL`, dense `siteId` runtime spans (`_babble_error_site()`), and cold `babble:env.captureStack` + `.wasm.map` offset resolution on `WASM_JS`.
- `BIP062-I6`: complete migration to semantic `DiagnosticCode`s (`E0001`–`E0610`, `W0001`–`W0005`), 8 subsystem `explain/*.md` files, `DiagnosticRegistryTestCase`, and live `DiagnosticExplainTestCase` doctests (168/168 passing).
- `BIP062-I7`: `babblebabble` `token.Span` `endLine`/`endCol`, delimiter stack, `EvalRuntime.sourceTexts` + O(1) TCO `callStack`, `WASM_BARE`-clean `diagnostic.ba`, and byte-identical `BabbleBabbleDiagnosticParityTestCase`.
- `BIP062-I8`: `.batest.md` & `-crib` `diagnostic` and `stacktrace` (`-O1`/`-O2` exact `[inlined]`) golden blocks, `babble-tests/src/test/batest/{diagnostics,debug}/`, live JDWP/JDI & Wasm VLQ metadata tests (`JvmDebugMetadataTestCase`, `WasmDebugMetadataTestCase`, `StackTraceTestCase`), 5-way parity across 6,073 cases, 14/14 JaCoCo gates, plugin ITs, dogfood builds, and byte-identical `scene.ppm`.

- Spans: `BIP062`, `BIP001`, `BIP004`, `BIP006`, `BIP008`, `BIP012`, `BIP014`, `BIP024`, `BIP025`, `BIP028`, `BIP029`, `BIP035`, `BIP038`, `BIP039`, `BIP040`, `BIP041`, `BIP051`, `BIP053`, `BIP055`

#### RM037 — Enumerations (`enum`) (`BIP056`)

Delivered [BIP056](04-implemented/bip056_enums.md) (`BIP056-D1`–`D15` settled; `BIP056-I1`–`I5` all landed) in two sequential PRs (`PR 1`: `BIP056-I1`–`I4` core feature + `EnumRange` + optimizer + Wasm + `babblebabble` parity + specs; `PR 2`: `BIP056-I5` full dogfooding + docs), adding first-class closed nominal `enum` declarations — both symbolic (`enum (...)`) and value-backed (`enum of T (...)` for exact-equality `const shared` types, disallowing `float`/`double`, no `: type` on constants, distinct backing values, explicit constant aliases `def ALIAS = CANONICAL`, and portable discrete `EnumRange`):
- `BIP056-I1`: pure-`SLL` `enum` grammar (`Babble.g4`), `Babblefmt`, `ClassShape.Kind.ENUM`, `TypeDescriptor`/`TypedModuleSummary`, `EnumChecker` (nominal typing, `BIP053-I3` `const shared` `of T`, no `: type` on constants, interface field satisfaction, pure initializers, declaration-order comparison, discrete `EnumRange` typing, `ValueOrder` monotonicity analysis, zero-capture & `ModalKindTable` `ALWAYS`), and AST-free `TypedTree` emission.
- `BIP056-I2`: `BIP038` `match` integration (`MatchTyper` qualified enum constants & discrete enum ranges, `MatchExhaustiveness` `Pat.BabbleEnumConst` across top-level/`E?`/unions/nested records/sequences/relational arms/discrete range arms, witnesses, reachability, narrowing, `MatchEffectAnalyzer`).
- `BIP056-I3`: `EnumRange` (`babble-runtime`), `Interpreter` (`EnumInterpreter`), `examples/babblebabble` (`BIP035`) parity (before `BIP056-I5` dogfooding so Level-2 self-hosting stays green), target-neutral `HIR` (`HirEnumInfo`, `HirPattern.BabbleEnumConst`, `HirVerifier`, `HirCanonicalPrinter`), and JVM backend (`EnumClassGen` real `java.lang.Enum<E>`, `MatchEmitter` O(1) `ordinal() + TABLESWITCH`, `babblec` AOT).
- `BIP056-I4`: `-O1`/`-O2` optimizer (`HirConstFolder`, `HirSccpPass` constant propagation + `IntBounds [0, N-1]` on `.ordinal` and disjoint-interval bounds on integer `.value`, `HirEGraphSimplifyPass` `ValueOrder` laws), WebAssembly 3.0 backend (`WasmEnumSystem` immutable struct globals, portable `$enum_range`, `WasmMatchEmitter` `br_table` on `wasm-js` and `wasm-bare`), and comprehensive `.batest.md` positive + adversarial (`BIP032`) suites.
- `BIP056-I5`: `std/` `*ErrorKind` migration (`IoErrorKind`, `NetErrorKind`, `SysErrorKind`, `FfiErrorKind`, removing `_IoSeal`/`_NetSeal`/`_SysSeal`/`_FfiSeal`), full dogfooding across all 12 `examples/babblebabble` tag families (`TokenKind`, `ValKind`, `FlowSignal`, `RangeKind`, `NumericRank`, `Visibility`, `NullMod`, `RestKind`, `InputStatus`, `IterKind`, `CoreCollectionKind`, `ArrayElemTag`, preserving `BabbleBabbleHost.java` bridge compatibility and Level-2 self-hosting + Wasm parity) and `examples/raytracer/` (`Axis` in `core/aabb.ba` / `core/core.ba` / `core/geometry/bvh.ba` and `SceneId` in `scenes/registry.ba` / `raytracer_*.ba` / `selftest.ba`, preserving open interfaces `Hittable`/`Material`/`Sdf` and byte-identical `examples/raytracer/assets/scene.ppm`), plus `README.md`/`docs/ARCHITECTURE.md`/`BIP044`/`BIP045` updates and promotion of `BIP056` to `04-implemented/`.

- Spans: `BIP056`, `BIP002`, `BIP008`, `BIP012`, `BIP016`, `BIP025`, `BIP031`, `BIP034`, `BIP035`, `BIP038`, `BIP039`, `BIP042`, `BIP044`, `BIP047`, `BIP051`, `BIP052`, `BIP053`, `BIP055`

#### RM036 — Sound core: `AliasHeap`, 2×3 capabilities & `TypedTree` closure (`BIP053`)

Delivered [BIP053](04-implemented/bip053_unified-capabilities-alias-heap-and-typed-tree.md) (`BIP053-D1`–`D15` settled; `BIP053-I1`–`I3` all landed): introduced canonical AST-free structured `TypedTree` (`org.babblelang.analysis.typed`) unifying all five front-end analyzers and `HirBuilder` (`BIP053-I1`), severed the transitive `Type → TypeNode` AST leak into `org.babblelang.analysis.model`, added backward `Liveness` and finite-height `AliasHeap` points-to/region graph with sound strong field updates retiring `Reachability.java` (`BIP053-I2`), and landed the unified 2×3 `{const, mut} × {unique, borrowed, shared}` reference capability grid (`Capability`, `QualType`, `BorrowLiveness`, `JavaCapabilityEnv`, optional `borrowed` and `const` surface keywords, type-side capability words, viewpoint adaptation, `AliasHeap`-gated `freeze`, and capability-preserving narrowing/`as`), retiring `frozen`, `Type.Frozen`, `Bridge 3`, `readOnlyNarrowedNodes`, and pre-name `paramModifier`, migrating `axioms/`, `std/`, `examples/raytracer/`, `examples/babblebabble/`, and `babble-tests/src/test/batest/`, verified by `CapabilityMatrixPropertyTestCase`, `AliasHeapPropertyTestCase`, `BorrowLivenessTestCase`, `capabilities/capability_matrix.batest.md`, `soundness/capability_soundness.batest.md` (with preemptive `BIP032` red-team checks, `0` open escapes), and the 7-scope coverage gate.

- Spans: `BIP053`, `BIP007`, `BIP008`, `BIP012`, `BIP015`, `BIP016`, `BIP027`, `BIP032`, `BIP035`, `BIP036`, `BIP038`, `BIP040`, `BIP043`, `BIP044`, `BIP050`, `BIP051`, `BIP052`

#### RM033 — Multi-module Maven split & `babble-maven-plugin` (`BIP055`)

Delivered [BIP055](04-implemented/bip055_multi-module-maven-and-babble-plugin.md) (`BIP055-D1`–`D9` settled; `BIP055-I1`–`I5` all landed): introduced `ServiceLoader` backend SPIs (`JvmScriptBackend`, `AotBackend` in `org.babblelang.compiler`, `SelfHostedEngineBackend` in `org.babblelang.engine`), `babble.classLoader` target-classpath isolation through analysis and codegen, `Launcher.open(...)` / library-mode `ProgramIndex`, and `JvmAotCompiler.compileDirectory(...)` (`BIP055-I1`); converted the single module into the 8-module Maven reactor (`babble-parent` + `babble-runtime` with `java.base`-only JPMS `module-info.java`, `babble-core`, `babble-backend-jvm`, `babble-backend-wasm`, `babble-cli`, standalone `babble-crib`, `babble-maven-plugin`, and `babble-tests` with `jacoco:report-aggregate` preserving all 7 `-Pbatest` coverage scopes and floors, `BIP055-I2`); implemented `babble-maven-plugin` (`compile`, `test-compile`, `package-jar`, `compile-wasm`, `format`, `format-check`) with isolated project `URLClassLoader`, Phase A fingerprinted skips/pruning (`BIP055-I3`), and Phase B per-module reverse-dependency incremental recompilation (`BIP055-I5`, verified byte-identical to clean builds across `-O0`, `-O1`, and `-O2` by `maven-invoker-plugin` ITs); and dogfooded it in standalone `examples/raytracer/pom.xml` (byte-identical `scene.ppm` from JVM JAR and Wasm) and standalone `examples/babblebabble/pom.xml` (extracting `babblebabble` out of the core reactor with pre-compiled `-O2` `Launcher` loading, amending `BIP035-D2`, `BIP055-I4`).

- Spans: `BIP055`, `BIP006`, `BIP009`, `BIP018`, `BIP025`, `BIP035`, `BIP041`, `BIP051`

#### RM032 — Unified `CallContract` & formal effect-checker architecture (`BIP052`)

Landed `BIP036-I1` (`FileFacts`, `TypingPass`, `TypingResults`, `DiagnosticSink`, single-source `SlotInference`, retiring `TypeChecker.resetPass()`) and rebuilt Babble's intra-procedural effect and ownership checker via [BIP052](04-implemented/bip052_unified-call-contract-and-effect-checker.md) (`BIP052-I1`–`I6`): AST-free, reflection-free `CallContract` semilattice (`SlotMode` adopted across `CallableSummary`/`JavaCallProfile`, `ReturnRecipe`, `CallbackClause`, `CallContract.join`, `CallContract.unknown`), single 8-step `CallTransfer.apply(...)` + `CallbackTransfer`, `CallTargetResolver` + `JavaCallLowering` + `CollectionEffectAnalyzer` + `EffectCallGraph`, lifetime-separated `EffectFlowState` + `EffectEscapeRules` (deleting `CallEffectAnalyzer`, `JavaCallResultOrigins`, `StoredValueEscapes`, and `BranchValueJoins` and isolating `java.lang.reflect.*` out of `EffectBodyWalker`), first-class `CaptureInfo` (`List<CapturedSlot>` with `(mut, shallow)`-bucketed `widen`) on `Reachability.Origin` (retiring `boundMethodReceivers` and enforcing `mut` on bound `mut` method selection), `SymbolicEffectSummary` + `TypedModuleSummary` `CallbackReturnSink[]`, `curated.ba` Java SAM `calling`/`storesCallback` axioms, and Tier 3 property tests (`CallTransferPropertyTestCase`, `EffectLatticePropertyTestCase`) verifying Soundness Laws L1–L8 directly on Java lattice values.

- Spans: `BIP052`, `BIP007`, `BIP016`, `BIP017`, `BIP019`, `BIP027`, `BIP028`, `BIP032`, `BIP034`, `BIP036`, `BIP038`, `BIP040`, `BIP044`, `BIP046`

#### RM031 — Standard library (`std/...`) & `babble.path` (`BIP051`)

Delivered [BIP051](04-implemented/bip051_standard-library.md) (`BIP051-D1`–`D25` settled; `BIP051-I0`–`I6`): native C/Java bitwise operators (`~`, `<<`, `>>`, `>>>`, `&`, `^`, `|`, and compound assignments) with class operator methods, contextual `io` keyword, static compile-time target-overlay resolution (`*.jvm.ba`/`*.wasm-js.ba`/`*.wasm.ba`/…), `babble.path` (`-I`) override precedence & user `.ba` fallback (`StdModuleSource`, `--no-std-override`, `babblec` AOT bundling), and Babble's strictly acyclic 4-layer standard library (`std/atoms` auto-imported prelude, `std/math` bit-exact `fdlibm`, `std/text`, `std/func` with `BIP042` `-O2` pipeline fusion resolving `BIP042-Q11`, `std/collections` with acyclic pure-Babble portable structures, `std/sys` with `Rng`/`Lcg32`, `std/time`, `std/io`, `std/net`, and `std/ffi`), migrating `examples/raytracer` directly to `std/math` and `std/sys.Lcg32`, verified across all JVM modes and WebAssembly 3.0 with `StdContractTestCase` and a report-only `Stdlib (std/**/*.ba)` JaCoCo coverage scope.

- Spans: `BIP051`, `BIP005`, `BIP006`, `BIP007`, `BIP011`, `BIP013`, `BIP016`, `BIP017`, `BIP018`, `BIP019`, `BIP020`, `BIP021`, `BIP025`, `BIP028`, `BIP031`, `BIP034`, `BIP038`, `BIP040`, `BIP042`, `BIP043`, `BIP047`, `BIP049`, `BIP050`

#### RM026 — `literally` optimization guard & `forever (...)` alignment (`BIP048`)

Delivered [BIP048](04-implemented/bip048_literally-optimization-guard.md) (`BIP048-D1`–`D10` settled; `BIP048-I1`–`I4`): the expression-level `literally ( ... )` optimization barrier (`LITERALLY NL* block`, pure `SLL`, `literally` in `memberName`) and `forever ( ... )` (`FOREVER NL* block`, `BIP048-D10`), transparent to types, effects and scoping; `HirExpr.Literally` keeps its body's exact `-O0` HIR under `-O1`/`-O2` and is an opaque value outside (never folded, CSE'd, hoisted or dropped, no bounds out, outer variables it touches forgotten or escaping), prints as `(literally ...)` in `hir` goldens, and costs nothing at run time in the interpreter, JVM bytecode and WebAssembly 3.0. Specs in `control/literally.batest.md` (with the `BIP032` adversarial trials) and `compiler/literally_barrier.batest.md`.

- Spans: `BIP048`, `BIP012`, `BIP014`, `BIP016`, `BIP024`, `BIP025`, `BIP029`, `BIP039`, `BIP042`, `BIP045`, `BIP047`

#### RM022 — `babblebabble` pure-Babble interpreter (`BIP035-I1`–`I5`)

Delivered [BIP035](03-in-progress/bip035_babblebabble.md) (`BIP035-D1`–`D12` settled; `BIP035-I1`–`I5` landed): a first-class 100% portable pure-Babble interpreter under `examples/babblebabble/src/main/babble/babblebabble/` (19 `WASM_BARE`-clean core modules dogfooding `BIP051` `std/text` + 3 thin host wrappers), `org.babblelang.babblebabble` host adapter (`Mode.BABBLEBABBLE`, opt-in `CribMode.BABBLEBABBLE`, extracted into standalone `examples/babblebabble/pom.xml` in `RM033` / `BIP055-I4`), 100% parse parity vs ANTLR4, 0 divergences across all portable `.batest.md` specs, byte-identical `examples/raytracer/assets/scene.ppm`, Level-2 meta-circular "`babblebabblebabble`" self-hosting, `Benchmarks` `-O0`/`-O1`/`-O2` rows, and `babblec -target wasm-js` `-O1`/`-O2` browser playground (`examples/babblebabble/playground.html` served via `-dev-server`). Optional `BIP035-P6` (self-hosted static type checker) is sequenced in `RM047`.

- Spans: `BIP035`, `BIP012`, `BIP013`, `BIP015`, `BIP020`, `BIP021`, `BIP024`, `BIP025`, `BIP026`, `BIP028`, `BIP029`, `BIP031`, `BIP034`, `BIP038`, `BIP040`, `BIP041`, `BIP047`, `BIP048`, `BIP051`

*(Partial deliveries also landed directly under their BIP numbers without separate milestone IDs: `-crib` server, JDWP coverage probes, and suite-baseline exact branch credit `BIP041-I1`–`I6`, and scalar bounds Layer 1 `BIP047-I1`–`I5`.)*

## Roadmap

The milestones below (`RM034`–`RM035`, `RM038`, `RM040`–`RM047`, updated after landing `RM033` / `BIP055`, `RM036` / `BIP053`, `RM037` / `BIP056`, `RM039` / `BIP062`, and `BIP043-I1`–`I6` / `BIP046-I4`) sequence every remaining planned BIP phase in execution order across five waves: `BIP015-Q1`/`Q3`–`Q8`, `BIP018-P0`–`P4`, `BIP026-P2`–`P5`, `BIP032-P1`–`P4`, `BIP033-P1`–`P6`, `BIP035-P6` (optional), `BIP036-P8`–`P9` (`WasmObjectSystem` and `AxiomData`), `BIP046-P1`–`P3`, `BIP047-P6`–`P7`, `BIP050-P1`–`P5`, and `BIP054-P1`–`P4`. Work that no BIP specifies yet is in the [backlog](#backlog-awaiting-a-bip); a milestone that needs one of those items starts by writing its BIP.

Every milestone ends with `mvn -B verify -PO2` green in all execution modes (`interpret`, `-O0`, `-O1`, `-O2`, `wasm-js -O1`/`-O2`, plus standalone `examples/raytracer/pom.xml` and `examples/babblebabble/pom.xml`), `ParserGrammarTestCase`, `RuntimeBoundaryTestCase`, `ArchitectureBoundaryTestCase`, `AxiomsTestCase`, `-format -check`, `mvn spotless:check`, the 7-scope `-Pbatest` coverage gate, and a byte-identical render of `examples/raytracer/assets/scene.ppm`. The exit criteria below list only what each milestone adds.

### Sequencing principles

- **Wave 1 — Zero-blocker wins (`RM034`–`RM035`, after `RM033` landed).** `RM034` groups five independent zero-blocker wins (`BIP018-P0` JDK 25/27 CI legs, `BIP054-P1` `AxiomParser`/JDK axioms/`throwsJavaError`, `BIP036-P8` `WasmObjectSystem` split, `BIP041-I6` `-crib` branch credit, and `BIP043-I1` thread-safe `Interpreter`, absorbing `BIP036`'s remaining `1,500–2,000`-LOC files into `periodic-refactor`), while `RM035` runs push-button SMT verification (`BIP046-P2`) on shipped, stable optimizer & `IntBounds` rules.
- **Wave 2 — The semantic keystone & core language (`RM038`, after `RM036` & `RM037` landed).** [BIP053](04-implemented/bip053_unified-capabilities-alias-heap-and-typed-tree.md) (`RM036`: `BIP053-I2` `TypedTree` transitive AST closure + `AliasHeap`, then `BIP053-I3` 2×3 capabilities retiring `frozen`, `Bridge 3`, and pre-name `paramModifier`) is the single highest-leverage semantic gate: six downstream tracks (`BIP054-P2`–`P4`, `BIP032`/`BIP046-P1`/`P3`, `BIP043`, `BIP050-P4`–`P5`, `BIP047` Layer 2, and `BIP033` where `const unique` natively replaces §7.3's `EffectBodyWalker` FBIP hack) avoid churn and throwaway proofs by building on it. [BIP056](04-implemented/bip056_enums.md) (`RM037`: `BIP056-I1`–`I5` all landed, including `std/` `*ErrorKind`, `babblebabble`, and `raytracer` dogfooding) delivers closed nominal `enum` declarations for `BIP050`'s Portable Core. [BIP054](01-drafts/bip054_java-interop-on-a-sound-core.md) (`RM038`) then finishes tiered Java interop on `RM036`'s capabilities.
- **Wave 3 — JDK editions & hardened verification (`RM040`–`RM041`, after `RM039` / `BIP062` landed).** With `RM039` (`BIP062` unified diagnostics, source spans, stack traces & debug info) landed across all 8 modules and `examples/babblebabble/`, `RM040` (`BIP018-P1` remainder + `BIP018-P2`) delivers `Babble 21`/`Babble 25` zero-ASM editions and `std/ffi/c` FFM; and `RM041` (`BIP032` + `BIP046-P1`/`P3`) builds property suites, `-Pescape`, and mechanized core proofs directly on the final 2×3 capability grid + `AliasHeap`.
- **Wave 4 — Verified parallelism & native compilation (`RM042`–`RM043`).** `RM042` refreshes `BIP043` onto `BIP053`'s 2×3 grid (`const shared` automatically `Sync`, `AliasHeap.isDeeplyUnique` subsuming `BIP043-Q4`), proves DRF & protocol safety via `BIP046-I4`, delivers `parallel (...)` + `std/parallel`, and layers JDK 28 `StructuredTaskScope` (`BIP018-P3`) + Valhalla `value class` (`BIP018-P4`). `RM043` (`BIP050`) adds sibling `babble-backend-native` (textual LLVM IR `.ll` + `clang`/`lld`, `-gc boehm` → `-gc perceus` + ORC over `BIP051` acyclic stdlib & `BIP053` `const unique`, implicit SIMD, stretch `ESP32`).
- **Wave 5 — Expressive language extensions & optional tracks (`RM044`–`RM047`).** `RM044` (`BIP047` Layer 2 bounded scalar types), `RM045` (`BIP033` tensors on `const unique` + `TensorBackend` SPI), `RM046` (`BIP015` Option 1 vs Option 6 + `BIP026` string templates — no longer on the compiler's critical path after `BIP053-I1` & `BIP035`), and optional `RM047` (`BIP035-P6` self-hosted static type checker inside standalone `examples/babblebabble/`).

```mermaid
flowchart LR
    subgraph W1["Wave 1: Quick Wins (Ready Now)"]
        RM034["RM034\nZero-Blocker Hygiene\nP0 / 54-P1 / 36-P8 / 41-P6 / 43-P1"]
        RM035["RM035\nBIP046-P2\nSMT Opt & Bounds"]
    end

    subgraph W2["Wave 2: Core Language & Sound Interop (RM036, RM037 done)"]
        RM038["RM038\nBIP054-P2..P4\nJava Interop on Sound Core"]
    end

    subgraph W3["Wave 3: Editions & Verification (RM039 done)"]
        RM040["RM040\nBIP018-P1..P2\nBabble 21 & 25"]
        RM041["RM041\nBIP032 + BIP046-P1/P3\n-Pescape & Core Proofs"]
    end

    subgraph W4["Wave 4: Parallelism & Native"]
        RM042["RM042 (In Progress)\nBIP043 + 46-I4 done\n18-P3..P4 remaining"]
        RM043["RM043\nBIP050\nNative LLVM & Perceus"]
    end

    subgraph W5["Wave 5: Extensions & Optional"]
        RM044["RM044\nBIP047-P6..P7\nBounded Scalar Types"]
        RM045["RM045\nBIP033\nTensors & Dim Safety"]
        RM046["RM046\nBIP015 + BIP026-P2..P5\nParser & Templates"]
        RM047["RM047 (Optional)\nBIP035-P6\nbabblebabble Typer"]
    end

    RM034 --> RM038

    RM034 --> RM040
    RM034 --> RM041

    RM034 --> RM042
    RM040 --> RM042

    RM034 --> RM044
```

*(Solid arrows denote hard or strong technical dependencies; dashed arrows denote recommended serial ordering to avoid file-move or churn conflicts.)*

### Summary table

| Wave  | Milestone |                                Slice                                |                              Remaining BIP work                              |                               Prerequisites                                |                                                                                                                                                                                                     Notes                                                                                                                                                                                                      |
|-------|-----------|---------------------------------------------------------------------|------------------------------------------------------------------------------|----------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **1** | **RM034** | Multi-JDK CI & zero-blocker hygiene                                 | `BIP018-P0`, `BIP054-P1` (`BIP036-P9` `AxiomData`), `BIP036-P8`, `BIP041-I6` | —                                                                          | Remaining quick wins (`BIP043-I1` thread-safe `Interpreter` already landed): JDK 25/27 CI + axioms, `AxiomParser`/JDK axioms/`throwsJavaError`, `WasmObjectSystem` split, and `-crib` branch credit.                                                                                                                                                                                                           |
| **1** | **RM035** | SMT verification of shipped optimizer & bounds rules                | `BIP046-Q1`–`Q6` (tool selection) → `BIP046-P2`                              | —                                                                          | Independent parallel track verifying shipped `AlgebraicRules`, `AlgebraicVerifier`, `BIP042` `PipelineRules R1`–`R8`, and `BIP047` `IntBounds`/`IntBoundsArithmetic`.                                                                                                                                                                                                                                          |
| **2** | **RM038** | Java interop on the sound core                                      | `BIP054-Q1`–`Q8` → `BIP054-P2`–`P4`                                          | `RM034` (`BIP054-P1`), `RM036` (done)                                      | Tiered `VERIFIED`/`TRUSTED` contracts, top-contract-by-default for unverified Java callees, and verification pockets over `BIP053`'s capability core.                                                                                                                                                                                                                                                          |
| **3** | **RM039** | Unified diagnostics, source spans, stack traces & debug info        | `BIP062-I1`–`I8`                                                             | `RM033`, `RM036` (done)                                                    | **Decided, zero blockers.** Unifies archived `BIP049` & `BIP058`: `java.base`-only `SourceSpan`/`BabbleFrame`/`DebugIndex` (`<scriptClass>.debug`), Rust-style `DiagnosticRenderer` + ~90–130 semantic codes & doctested `--explain`, `Interpreter`/`babblebabble` O(1) TCO frames, `InlineSite` + SMAP + JVM LVT, Wasm `name`/`.wasm.map`/`captureStack`, and `.batest.md` `diagnostic`/`stacktrace` goldens. |
| **3** | **RM040** | `Babble 21` & `Babble 25` editions                                  | `BIP018-P1` *(edition remainder)*, `BIP018-P2`                               | `RM033` (done), `RM034` (`BIP018-P0`); `RM036` recommended ahead of `lazy` | `TargetProfile`, `PlatformRuntime`, `BytecodeInspector`, `babblec -target N`, `babble-21`, and zero-ASM `babble-25` (Class-File API `HirEmitter`, `ScopedValue`, `lazy def`/`scoped def`, `std/ffi/c` FFM).                                                                                                                                                                                                    |
| **3** | **RM041** | Adversarial soundness (*The Great Escape*) & mechanized core proofs | `BIP032-P1` *(remaining)*, `BIP032-P2`–`P4`; `BIP046-P1`, `BIP046-P3`        | `RM034` (`BIP041-I6`), `RM036` (`BIP053-I2`, `BIP053-I3`)                  | Runs post-`RM036` so `TypeAlgebraPropertyTestCase`, `-Pescape` generators, and Tier 1 / Featherweight Babble proofs verify the final 2×3 capability grid + `AliasHeap` + `CallContract` (`BIP046-P1` may optionally co-verify `BIP053` §4 early).                                                                                                                                                              |
| **4** | **RM042** | Verified structured parallelism, `Babble 28` & Valhalla             | `BIP018-P3`–`P4` *(`BIP046-I4` & `BIP043-I1`–`I6` done)*                     | `RM036` (done), `RM040` *(for `BIP018-P3`–`P4`)*                           | Lean 4 DRF/protocol proof (`BIP046-I4`) and full `BIP043-I1`–`I6` (`Send`/`Sync`, `threadsafe`, `parallel (...)`, `std/parallel`, thread-safe `Interpreter`, raytracer) landed on `PlatformRuntime` SPI; `StructuredTaskScope` (`babble-28`) & Valhalla (`babble-28-preview`) remain once JDK 28+ is targeted.                                                                                                 |
| **4** | **RM043** | Native compilation (LLVM IR, Perceus RC & `ESP32`)                  | `BIP050-Q1`–`Q7` → `BIP050-P1`–`P5` (`P5` stretch)                           | `RM033` (done), `RM036` (`const unique` for `P4`–`P5`), `RM037` (done)     | Pure-Java `HIR` → textual LLVM IR `.ll` + `clang`/`lld` in sibling `babble-backend-native`, `-gc boehm` → `-gc perceus` + ORC, implicit SIMD auto-vectorization, `axiom native.c.<sym>`, and stretch `-gc none` `ESP32`.                                                                                                                                                                                       |
| **5** | **RM044** | Bounded scalar types (`BIP047` Layer 2)                             | `BIP047-P6`–`P7`                                                             | `RM034` (`AxiomData`), `RM036` (finalized `TypeAlgebra`/`TypedTree`)       | Decided, optional follow-up on shipped Layer 1 (`BIP047-I1`–`I5`): pure-`SLL` `int(> 0, != 5)` / `int(0..<100)`, `range` typing, `match` exhaustiveness, and bounded `BIP019` axioms.                                                                                                                                                                                                                          |
| **5** | **RM045** | Tensors with dimensional safety                                     | `BIP033-P1`–`P6`                                                             | `RM033` (done), `RM036` (`const unique` replaces §7.3 hack)                | Decided: `float16`/`bfloat16`, immutable `tensor of (DType, ...)`, E-graph `DimAlgebra`, `matmul`/`einsum`, `const unique` FBIP reuse, `java.base` strided runtime, and micro-Transformer milestone.                                                                                                                                                                                                           |
| **5** | **RM046** | Front-end parser decision & string templates                        | `BIP015-Q1`, `Q3`–`Q8`; `BIP026-Q4`–`Q10` → `BIP026-P2`–`P5`                 | `RM036` (`TypedTree` + final capabilities)                                 | Settle Option 1 (keep ANTLR4) vs. Option 6 (port `babblebabble`'s Pratt parser) before `BIP026-P2` lexer modes, then build lazy `t"..."` templates & `-O1` `StringConcatFactory` lowering.                                                                                                                                                                                                                     |
| **5** | **RM047** | Self-hosted static type checker in `babblebabble` *(optional)*      | `BIP035-P6`                                                                  | `RM033` (done), `RM036` (done), `RM037` (done)                             | Optional stretch milestone inside standalone `examples/babblebabble/`: Hierarchy 1 (`BIP044`) static type checker (`typechecker.ba`), including `enum`s (and `RM044` bounded scalars if landed).                                                                                                                                                                                                               |

>>>>>>> d434f8f (BIP043: verified structured parallelism, thread-safe interpreter, Send/Sync, @THREADSAFE, parallel (...), and std/parallel)

---

### RM034 — Multi-JDK CI & zero-blocker hygiene (`BIP018-P0`, `BIP054-P1`, `BIP036-P8`, `BIP041-I6`, `BIP043-I1`)

Land five self-contained, zero-blocker safety nets and structural cleanups (each can land as an independent PR in any order, before or after `RM033`):

- **Spans:** `BIP018`, `BIP019`, `BIP030`, `BIP036`, `BIP041`, `BIP043`, `BIP054`
- **Depends on:** nothing remaining.
- **Deliverables:**
  - `BIP018-P0` (JDK 25 & 27 CI legs): add JDK 25 LTS and JDK 27 GA legs to `.github/workflows/maven.yml` (with `--illegal-final-field-mutation=deny` on JDK 26+ per `JEP 500`), add axioms in `curated.ba` for `java.lang.IO`, `Gatherer`/`Gatherers`, and `java.lang.foreign.*`, and document Leyden AOT cache training (`-XX:AOTCacheOutput=app.aot`).
  - `BIP054-P1` (completing `BIP036-P9`'s `AxiomData` split): extract `AxiomParser.java` out of `AxiomData.java` (`1,980` LOC, adding `AxiomData` to `AST_FREE_ANALYSIS_CORES`), add declarative `unordered` and `aliasesElements` JDK axioms in `curated.ba`, infer `throwsJavaError` in `BytecodeEffectAnalyzer` across SCCs, and delete the last hardcoded JDK whitelists in `JavaEffectResolver` and `JavaCallLowering`.
  - `BIP036-P8` (finishing `BIP036`'s remaining god-class split): extract `WasmDispatchTableGen.java` from `WasmObjectSystem.java` (`1,898` LOC) — with `BIP036-I1`/`I3`/`I5`/`I6`/`I7` landed and `P2`/`P4` retired, this closes `BIP036` as a blocking track while the remaining `25` files between `1,500`–`2,000` LOC are trimmed incrementally via `periodic-refactor`.
  - `BIP041-I6` *(landed)*: `probeBaseline=<glob>` + `--root` in `-crib` coverage probes with a file-fingerprinted per-probe baseline cache (cleared on `POST /recycle`), exact branch credit over suite-missed arms, and already-covered target reporting (`baselineReached`, `probesAlreadyCovered`).
  - `BIP043-I1`: thread-safe `Interpreter` (eliminating mutable current-scope fields and auditing runtime caches), fixing the sole entry in `AGENTS.md`'s *Known issues* so multi-threaded `examples/raytracer/raytracer_jvm.ba` renders run interpreted.
- **Exit criteria:** CI green on JDK 21, 25, and 27 (`babble.axioms.report` reviewed on each); `AxiomData` in `AST_FREE_ANALYSIS_CORES` with zero hardcoded JDK tables; `WasmObjectSystem` split with byte-identical `.wasm`/`wat` goldens; `-crib` `probeBaseline` unit tests green; multi-threaded interpreted ray-tracer test green.

### RM035 — SMT verification of shipped optimizer & bounds rules (`BIP046-P2`)

Start [BIP046](03-in-progress/bip046_formal-verification-strategies.md) with its highest-ROI, immediately-ready quick win — push-button SMT / bitvector verification of already-shipped, stable optimizer and bounds transfer rules, completely outside `babble-runtime.jar` and normal `mvn test`.

- **Spans:** `BIP046`, `BIP014`, `BIP027`, `BIP031`, `BIP042`, `BIP045`, `BIP047`
- **Depends on:** nothing remaining (independent parallel track).
- **Deliverables:**
  - Settle `BIP046-Q1`–`Q6` (tool selection & containerized zero-`sorry`/zero-`admit` workspace).
  - `BIP046-P2`: SMT / bitvector verification of `AlgebraicRules`, `AlgebraicVerifier` transfer functions, `BIP042` `PipelineRules` `R1`–`R8`, and `BIP047` `IntBounds` / `IntBoundsArithmetic`, locking any discovered counterexamples into `babble-tests/src/test/batest/soundness/`.
- **Exit criteria:** reproducible containerized SMT verification suite passing cleanly, with any counterexamples fixed and regressed in `babble-tests/src/test/batest/soundness/`.

### RM038 — Java interop on the sound core (`BIP054-P2`–`P4`)

Complete [BIP054](01-drafts/bip054_java-interop-on-a-sound-core.md) (`BIP054-D3`–`D4` proposed, settle `BIP054-Q1`–`Q8`) on top of `RM036`'s sound capability core.

- **Spans:** `BIP054`, `BIP019`, `BIP028`, `BIP030`, `BIP032`, `BIP052`, `BIP053`
- **Depends on:** `RM034` (`BIP054-P1`) and `RM036` (`BIP053-I2`, `BIP053-I3`).
- **Deliverables:**
  - `BIP054-P2`–`P4`: tier-labelled `VERIFIED`/`TRUSTED` contracts, top contract by default for unverified Java callees stated in `BIP053` capability terms, and verification pockets (Babble-compiled classes, bytecode analysis, runtime boundary checks, curated axioms).
- **Exit criteria:** `AxiomsTestCase` green; `-crib` `>= 90%` coverage and preemptive `BIP032` trials against the Java provider (`0` escapes) per phase; full `./src/tools/ci_gate.sh` and byte-identical `scene.ppm`.

### RM040 — `Babble 21` & `Babble 25` editions (`BIP018-P1`–`P2`)

Layer [BIP018](02-decided/bip018_tracking-java-improvements.md)'s edition architecture onto `RM033`'s multi-module reactor and deliver a zero-ASM `Babble 25` edition on JDK 25 LTS.

- **Spans:** `BIP018`, `BIP006`, `BIP014`, `BIP019`, `BIP025`, `BIP034`, `BIP039`, `BIP040`, `BIP051`, `BIP055`
- **Depends on:** `RM033` (`BIP055` supersedes `BIP018-P1`'s module split) and `RM034` (`BIP018-P0` JDK 25/27 CI legs); `RM036` (`BIP053-I3`) recommended ahead of `lazy def`/`scoped def` so immutability checks use `BIP053` rather than retired `frozen`. (`RM015` `BIP014` completion and `BIP039` narrowing `P2` to `HirEmitter` alone have already landed.)
- **Deliverables:**
  - `BIP018-P1` *(edition remainder after `BIP055`)*: `TargetProfile` record, `java.base`-only `PlatformRuntime` SPI + `Jdk21PlatformRuntime` polyfill in `babble-runtime`, `BytecodeInspector` SPI extracting ASM out of `babble-core`, `babblec -target 21|25|28|28-preview` reconciled with `CompilationTarget`, and `babble-21` edition packaging.
  - `BIP018-P2`: `babble-backend-classfile` (`--release 24`, `JEP 484` `java.lang.classfile` for unified `HirEmitter`, `ClassFile.verify`, and `ClassFileInspector` — zero ASM), `babble-runtime-jdk25` (`JEP 506` `ScopedValue`), `babble-25`, pure-`SLL` `lazy def` and `scoped def` + `with ... then (...)` (including WebAssembly 3.0 lowering), and `std/ffi/c` (`BIP051-D12`, `-target 22+`) wired to `java.lang.foreign` FFM.
- **Exit criteria:** identical results across `interpret`, `babble-21`, `babble-25`, `babble-25 -target 21`, and WebAssembly 3.0; zero ASM on `babble-25`'s dependency graph; module boundary tests green.

### RM041 — Adversarial soundness (*The Great Escape*) & mechanized core proofs (`BIP032`, `BIP046-P1`, `BIP046-P3`)

Complete [BIP032](03-in-progress/bip032_the-great-escape.md) and build [BIP046](03-in-progress/bip046_formal-verification-strategies.md)'s Tier 1 lattices and Tier 2/4 Featherweight Babble calculus directly on `RM036`'s finalized 2×3 capability grid, `AliasHeap`, and `BIP052`'s `CallContract` — avoiding throwaway generators and proofs of retired `frozen`/`Reachability.Origin`.

- **Spans:** `BIP032`, `BIP046`, `BIP041`, `BIP007`, `BIP008`, `BIP014`, `BIP016`, `BIP017`, `BIP019`, `BIP025`, `BIP027`, `BIP028`, `BIP029`, `BIP030`, `BIP034`, `BIP038`, `BIP039`, `BIP044`, `BIP047`, `BIP052`, `BIP053`
- **Depends on:** `RM034` (`BIP041-I6`), `RM035` (`BIP046` tool choice), and `RM036` (`BIP053-I2`, `BIP053-I3`). *(Note: `BIP046-P1` may optionally co-verify `BIP053` §4's 2×3 matrix ahead of `RM036` landing.)*
- **Deliverables:**
  - *Already landed:* `BIP041-I1`–`I5` (`-crib`), 24 red-team/remediation rounds locked into `27` `babble-tests/src/test/batest/soundness/` suites (`1` open jailbreak tracked as a design trade-off), and `EffectLatticePropertyTestCase` + `CallTransferPropertyTestCase` (`BIP052-I6`).
  - `BIP032-P1` *(remaining)*: `TypeAlgebraPropertyTestCase` and `AxiomSoundnessTestCase`.
  - `BIP032-P2`–`P4`: Tier 1 runtime canary oracles, parallel-safe Tier 2 multi-mode differential/verifier oracle, layered combinatorial-matrix + AST + corpus/EMI generators, parse-tree-guided `.batest.md`-emitting delta-minimizer, `<= 5s` `EscapeSmokeTestCase`, opt-in `-Pescape` soak profile, and full remediation of confirmed escapes across all 6 surfaces (including portable Wasm parity).
  - `BIP046-P1` & `BIP046-P3`: mechanized Tier 1 lattices (`Purity`, `EffectSet`, `CallContract`, `Capability` 2×3 transfer/view relations, `AliasHeap`, `ModalKindTable`, `TypeVariance`, core `TypeAlgebra`) and "Featherweight Babble" core calculus (Progress, Preservation, Deep Immutability, Heap-Frame Non-Interference, No Heap Pollution) plus an executable VGD differential oracle wired into `BIP032`/`-crib`.
- **Exit criteria:** `EscapeSmokeTestCase` (`<= 5s` deterministic smoke in `mvn test`), Tier 3 white-box property suites green, `0` untriaged `S0`/`S1` escapes from `-Pescape` soak, and reproducible containerized proof check with zero `sorry`/`admit`/untrusted axioms.

### RM042 — Verified structured parallelism, `Babble 28` & Valhalla (`BIP043`, `BIP046-I4`, `BIP018-P3`–`P4`)

Refreshed [BIP043](04-implemented/bip043_parallelism.md) onto `RM036`'s 2×3 capability grid (`const` + `Send` → `Sync`; type-side modifiers; `AliasHeap.isDeeplyUnique` resolving `BIP043-Q4`), formally verified Data-Race Freedom and runtime protocol invariants in Lean 4 before writing parallel code (`BIP046-I4`), and delivered verified structured parallelism (`parallel (...)`, `std/parallel`, thread-safe `Interpreter`, and `examples/raytracer` migration) over a `ServiceLoader`-extensible `PlatformRuntime` SPI. JDK 28 `StructuredTaskScope` and Valhalla value classes (`BIP018-P3`–`P4`) remain planned once JDK 28+ is targeted.

- **Spans:** `BIP043`, `BIP046`, `BIP018`, `BIP007`, `BIP002`, `BIP011`, `BIP016`, `BIP017`, `BIP020`, `BIP021`, `BIP022`, `BIP025`, `BIP042`, `BIP051`, `BIP053`
- **Depends on:** `RM036` (`BIP053-I2`, `BIP053-I3`, done), `RM040` (`BIP018-P1`–`P2` for `BIP018-P3`–`P4`). (`RM031` `std/...` already landed.)
- **Deliverables:**
  - `BIP046-I4` *(done)*: Lean 4 (`v4.36.0`, `formal/BabbleFormal/*.lean`, `./formal/verify.sh`, zero `sorry`, zero custom axioms) Data-Race Freedom proof for `BIP043` over `BIP053`'s 2×3 capability grid (`parallel (...)`, `Send`/`Sync`, `@THREADSAFE`, scoped `unique` borrowing, disjoint `move`), adaptive chunking & fail-fast structured cancellation protocol invariants, and `std/parallel.reduce` partition-tree equivalence.
  - `BIP043-I1`–`I6` *(done)*: thread-safe `Interpreter`, `java.base`-only `PlatformRuntime` SPI & `ParallelSupport`, settled `BIP043-D10`–`D15` (`Q1`–`Q6`), auto-derived erased `Send`/`Sync` marker interfaces, pure-by-default `threadsafe` inference, scoped `unique` borrowing & disjoint in-place parallel mutation, `parallel (def ...) [then (...)]`, portable `std/parallel` combinators (`map`, `mapLong`, `filter`, `reduce`, `forEach`, `fill`, `mapInPlace`, `forEachMut`, sequential lowering on Wasm 3.0), `examples/raytracer` migration, and adversarial `BIP032` DRF regression tests.
  - `BIP018-P3` *(remaining)*: `babble-runtime-jdk28` (`JEP 543` `StructuredTaskScope`), `babble-28`, and `JEP 544` Leyden AOT Code Compilation benchmarks.
  - `BIP018-P4` *(remaining)*: profile-gated `babble-backend-valhalla` (`-Pjdk28-preview`) emitting `JEP 401` `value class` for Babble `record`s (extending `java.lang.Object` directly per `BIP020-D18`) and `JEP 539` `ACC_STRICT_INIT | ACC_FINAL` on immutable `def` fields, packaged in `babble-28-preview`.
- **Exit criteria:** DRF proof green; multi-threaded differential tests across `Interpreter` and compiled modes; race-freedom checks on `parallel (...)` and `std/parallel`; Wasm 3.0 sequential portability parity; Argon allocation and throughput benchmarks across editions.

### RM043 — Native compilation: LLVM IR, Perceus RC & `ESP32` (`BIP050`)

Settle [BIP050](01-drafts/bip050_compiling-to-native.md) (`BIP050-Q1`–`Q7`; `Q3` namespace already settled as `axiom native.c.<sym>` by `BIP051-D20`) and deliver whole-program native AOT compilation as a clean sibling module `babble-backend-native` (`AotBackend` SPI from `RM033`) emitting textual LLVM IR (`.ll`) + `clang`/`lld` targeting `x86-64`, `ARM64`, implicit SIMD auto-vectorization, and stretch tiny-footprint `ESP32` / static no-GC profiles.

- **Spans:** `BIP050`, `BIP006`, `BIP007`, `BIP014`, `BIP016`, `BIP020`, `BIP022`, `BIP024`, `BIP025`, `BIP028`, `BIP029`, `BIP031`, `BIP034`, `BIP038`, `BIP039`, `BIP040`, `BIP041`, `BIP042`, `BIP044`, `BIP047`, `BIP051`, `BIP053`, `BIP055`, `BIP056`
- **Depends on:** `RM033` (`AotBackend` SPI → sibling `babble-backend-native`), `RM036` (`const unique`/`const shared` for `P4`–`P5`), and `RM037` (`enum` in Portable Core, done). Builds directly on landed `BIP051` acyclic pure-Babble `std/collections` and `std/ffi/c`.
- **Deliverables:**
  - `BIP050-P1`: generalize `WasmPortabilityChecker` → shared `PortabilityChecker`, add `CompilationTarget.NATIVE`, pure-Java textual `.ll` emitter in `babble-backend-native` with `BIP029` `ll` goldens and `opt -passes=verify`, minimal C runtime + Boehm GC (`-gc boehm`), scalars, closures, `BIP024` tail calls, and uniform explicit error-return `BIP028` exceptions.
  - `BIP050-P2`: full Portable Core lowering (objects, `record`s with `FbipReusePass` `RecordReuse`, `enum` singletons & `switch`, interfaces/itables, covariant arrays, Compact Strings, shared Babble-written core collections & ranges, `match`, `init`, multi-module linking) + byte-identical `examples/raytracer/assets/scene.ppm` on `x86-64` and `ARM64`.
  - `BIP050-P3`: `BIP044`/`BIP047` LLVM attributes (`memory(none)`, `nounwind`, `noalias`, `!invariant.load`, `!range`/`llvm.assume`) unlocking implicit SIMD auto-vectorization (`AVX2`/`AVX-512`, `NEON`/`SVE`), zero-grammar-change `axiom native.c.<sym>` C FFI (`std/ffi/c`), and portable `.batest.md` / `-crib` / `Containerfile.ci` parity.
  - `BIP050-P4`: ownership-driven Perceus RC + ORC trial-deletion cycle collector (`-gc perceus`) exploiting `BIP053` `const unique`/`mut unique`/`borrowed`/`const shared`, `FbipReusePass`, and `BIP051` + `ModalKindTable` acyclicity.
  - `BIP050-P5` *(stretch)*: compile-time `NoGcChecker` (`-gc none`) for deterministic `unique`/stack-only Babble targeting `ESP32` (`riscv32-esp-elf` / Espressif LLVM `Xtensa`).
- **Exit criteria:** 100% portable `.batest.md` parity across `interpret`, JVM `-O0`/`-O1`/`-O2`, Wasm `-O1`/`-O2`, and Native `-O1`/`-O2` (`opt -passes=verify` clean), zero new Maven dependencies, and byte-identical `examples/raytracer/assets/scene.ppm` benchmarked against HotSpot C2 `-O2`.

### RM044 — Bounded scalar types (`BIP047` Layer 2)

Deliver the opt-in surface layer of [BIP047](03-in-progress/bip047_scalar-bounds.md) (`BIP047-D9`–`D10`, `BIP047-D14`–`D17` settled) on top of shipped Layer 1 disjoint-interval `IntBounds` (`BIP047-I1`–`I5`), exposing refined integral types directly in Hierarchy 1 (`BIP044`) and through `TypedTree` (`BIP053`).

- **Spans:** `BIP047`, `BIP008`, `BIP011`, `BIP012`, `BIP019`, `BIP023`, `BIP025`, `BIP031`, `BIP038`, `BIP044`, `BIP053`
- **Depends on:** `RM034` (`BIP054-P1` `AxiomData` split) and `RM036` (finalized `TypeAlgebra`/`Narrowing`/`TypedTree`).
- **Deliverables:**
  - `BIP047-P6`: pure-`SLL` bounded scalar type syntax (`int(> 0, != 5)`, `int(0..<100)`, `char('a'..'z')`) backed by `IntBounds`, set-inclusion subtyping/narrowing in `TypeAlgebra` (erased to unboxed JVM/Wasm/Native primitives), `TypedTree` emission, `is`/`as` runtime checks across `Interpreter`/JVM/Wasm, and seeding initial parameter/field/return bounds into Layer 1 CVRP.
  - `BIP047-P7`: derived `range of int(lo..hi)` typing on `BIP031` range literals, `BIP038` `match` exhaustiveness & reachability over bounded scalars, and self-documenting bounded return/parameter types in `BIP019` axioms.
- **Exit criteria:** pure-`SLL` parsing, `.batest.md` specs across all JVM modes and WebAssembly 3.0 covering subtyping, narrowing, `is`/`as`, `match` exhaustiveness, and CVRP integration, with zero boxing overhead on erased bounded scalars.

### RM045 — Tensors with dimensional safety (`BIP033`)

Deliver [BIP033](02-decided/bip033_tensors.md) (`BIP033-D1`–`D13` settled), adding ML-first core `float16`/`bfloat16` scalars and immutable, dimensionally-safe `tensor of (DType, ...)` types on top of `RM036`'s `const unique` capability (natively replacing §7.3's `EffectBodyWalker` FBIP workaround) and `RM033`'s `babble-runtime` `TensorBackend` SPI.

- **Spans:** `BIP033`, `BIP011`, `BIP012`, `BIP013`, `BIP014`, `BIP016`, `BIP017`, `BIP019`, `BIP020`, `BIP021`, `BIP023`, `BIP025`, `BIP027`, `BIP028`, `BIP029`, `BIP034`, `BIP039`, `BIP047`, `BIP051`, `BIP053`, `BIP055`
- **Depends on:** `RM033` (`babble-runtime` `module-info.java` `uses TensorBackend`) and `RM036` (`TypedTree` + `BIP053-I3` `const unique` & type-side modifiers). (`RM044` optional synergy; `RM042`/`RM043` accelerate downstream.)
- **Deliverables:**
  - `BIP033-P1`: full core `float16` & `bfloat16` scalars (`Float16`/`BFloat16 extends Number`, `PrimitiveKind.binaryPromote` DAG, unboxed `short` carrier with `Bootstrap.typedCallTagged` disambiguation, contextual & suffix literals, axioms).
  - `BIP033-P2`–`P4`: predicate-free pure-`SLL` `tensor` grammar & unified `of (...)` type/shape application, `DimAlgebra` (polynomial + `org.babblelang.ir.egraph` solver with `D == H * K` constraints), directional label-preserving axis labels, `dyn` narrowing / `withDims`, `java.base`-only strided runtime & `TensorBackend` SPI (backed by `std/atoms.MemoryBuffer`, with optional compiled-region hook), `const unique` FBIP ownership on immutable tensors, scalar + labeled-subset broadcasting, reductions, `matmul`/`matmulAccum`, and compile-time checked `einsum`/`contract`.
  - `BIP033-P5`–`P6`: structured `HIR` tensor nodes, `-O1`/`-O2` elementwise loop fusion, E-graph view simplification, small-tensor SROA (`O9`), FBIP `TensorReuse` (`O10`), pure-region lowering readiness for optional StableHLO/XLA backends, and a dimensionally-safe micro-Transformer forward-pass milestone in `examples/`.
- **Exit criteria:** 100% pure-`SLL` parsing, `.batest.md` differential & `HIR`/`wat` goldens across all modes, `RuntimeBoundaryTestCase` (`java.base`-only), and byte-identical micro-Transformer output across `interpret`, `-O0`, `-O1`, `-O2`, and `babblec` AOT jar.

### RM046 — Front-end parser decision & string templates (`BIP015`, `BIP026`)

Settle [BIP015](01-drafts/bip015_ast-in-the-front-end.md) before the lexer-mode split, then build [BIP026](03-in-progress/bip026_multiline-strings-and-string-templates.md) string templates on the chosen front end.

- **Spans:** `BIP015`, `BIP026`, `BIP012`, `BIP014`, `BIP016`, `BIP017`, `BIP019`, `BIP029`, `BIP035`, `BIP053`
- **Depends on:** `RM036` (`BIP053-I1`/`I2` already completes `BIP015` §1.1 layering; `BIP026-P4` closure/policy effects use final capabilities).
- **Decision first:** settle `BIP015-Q1`, `Q3`–`Q8` (`BIP015-Q2` is moot). Because `BIP053-I1` confined ANTLR4 strictly to the front end (eliminating Option 2's rationale) and `RM022` (`BIP035`) proved Option 6 in 3.3k LOC with 100% parse parity, the choice reduces cleanly to **Option 1** (keep ANTLR4 in the front end and split `BabbleLexer.g4`/`BabbleParser.g4`) vs. **Option 6** (port `babblebabble`'s hand-written lexer + RD/Pratt parser to Java, dropping `antlr4-runtime` and `antlr4-maven-plugin`). A migration, if chosen, lands first with identical parses and `BabbleSession.classify` results so `BIP026-P2` is written once.
- **Deliverables:**
  - `BIP026-P2`: settle `BIP026-Q4`–`Q10` and implement template syntax (`t"..."`, `t"""..."""`, `rt"..."`, `t$$"""..."""`, `$(expr)`) through lexer modes, with formatter and `classify` support.
  - `BIP026-P3`–`P4`: `java.base`-only `Template` and `Placeholder` with lazy memoization, `template`/`placeholder` core types, evaluation policies (`tmpl.eval(policy)`) and effect/capability tracking.
  - `BIP026-P5`: constant folding and `StringConcatFactory` lowering of direct `.render()` calls at `-O1`.
- **Exit criteria:** template specifications and effect tests, no `Template` allocation on a direct `.render()`, and the coverage gate extended to the parser if ANTLR4 goes (`BIP015-Q8`).

### RM047 — Self-hosted static type checker in `babblebabble` (`BIP035-P6`, *optional*)

Deliver optional `BIP035-P6` from [BIP035](03-in-progress/bip035_babblebabble.md) inside standalone `examples/babblebabble/`, adding a pure-Babble `BIP044` Hierarchy 1 static type checker (`typechecker.ba`) to `babblebabble`.

- **Spans:** `BIP035`, `BIP008`, `BIP011`, `BIP022`, `BIP038`, `BIP044`, `BIP053`, `BIP055`, `BIP056`
- **Depends on:** `RM033` (`examples/babblebabble/` extraction), `RM036` (final surface type syntax without `frozen`/pre-name modifiers), and `RM037` (`enum` typing & exhaustiveness, done; optionally `RM044` bounded scalars if landed).
- **Deliverables:** `BIP035-P6`: portable pure-Babble `typechecker.ba` checking Hierarchy 1 data types, narrowing, generics, unions/intersections, `match` exhaustiveness, and `enum`s with standalone static type-error parity against the Java `TypeChecker`.
- **Exit criteria:** `examples/babblebabble/` builds cleanly with `babble-maven-plugin`, stays `WASM_BARE`-clean, and passes static type-error parity across portable `.batest.md` error specs.

### Backlog awaiting a BIP

Planned work no BIP specifies yet, gathered from decisions of implemented BIPs, red-team findings, the [README](../../README.md)'s planned features and ray-tracer lessons, and [AGENTS.md](../../AGENTS.md)'s known issues. An item a milestone needs gets its BIP when that milestone starts; the others can be proposed at any time.

|                                                               Item                                                               |                                                       Source                                                        | Needed by |
|----------------------------------------------------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------------|-----------|
| Destructuring definitions, including `for (k, v) in m`                                                                           | `BIP005-D3`, `BIP013` §8 (can reuse `BIP038` patterns)                                                              | —         |
| Babble `sealed interface` declarations *(native `enum`s specified in `BIP056`)*                                                  | `BIP038-D3` (the `permittedSubtypes` hook of its exhaustiveness checker)                                            | —         |
| `yield` generator functions                                                                                                      | `BIP013`, [README](../../README.md)                                                                                 | —         |
| Labelled `break` / `continue` for nested loops                                                                                   | `BIP013-D10`                                                                                                        | —         |
| Bare names for a class's own members in its body                                                                                 | [README](../../README.md) ray-tracer lessons, `BIP040` §1.3                                                         | —         |
| Structural object types                                                                                                          | `BIP003` §6, `BIP002-D13`                                                                                           | —         |
| Indexing and slice syntax on `array of T`, `list`, `map`, `string` and `tensor`                                                  | `BIP008` §5.1, `BIP033` §12 (`BIP020` has `get`/`set`; `BIP031` has ranges for slices)                              | —         |
| Unbounded / open-ended ranges (`..10`, `0..`)                                                                                    | `BIP031` §1.3                                                                                                       | —         |
| Class `==` / `toString` protocol override & type-parameter-dependent effect forwarding (Wasm `std/collections` value-parity fix) | `BIP032` Round 23 (`babble-tests/src/test/batest/jailbreaks/opt_r5_wasm_std_collections_object_protocol.batest.md`) | —         |
| Optional `identity(...)` monoid clause on `associative`                                                                          | `BIP007-D3`, `BIP043-Q5`                                                                                            | —         |
| Additive `...` axiom refinement (`fn ... idempotent foldable` layering algebraic traits onto bytecode-inferred effects)          | `BIP030-D3` §8                                                                                                      | —         |
| Full static throw-set inference per callable/Java method (relaxing `BIP028-D7` dead-catch/`nothrow` conservatism)                | `BIP028` §6.1                                                                                                       | —         |
| Constant / loop-invariant loop-condition checks for `forever`                                                                    | `BIP024` §8                                                                                                         | —         |
| E-graph pipeline extensions: 4-way / `commutative` multi-accumulator reduction & `PIPE_FLAT_MAP` nested-loop fusion              | `BIP042-Q9`, `BIP042-Q10`                                                                                           | —         |
| Babble macros & compiled `comptime` evaluation                                                                                   | `BIP014-D4`, `BIP015` §7.3                                                                                          | —         |
| IDE / Language Server Protocol (LSP) support & error-resilient parsing                                                           | `BIP015` §7.2, `BIP004` §8                                                                                          | —         |
| Functional automatic differentiation (`grad`, `valueAndGrad`, `vjp`, `jvp`) over immutable tensors                               | `BIP033-D13`, `BIP033` §10.3, §12                                                                                   | —         |
| Optional StableHLO / XLA (PJRT) region backend and `BIP018` SIMD/FFM tensor backends (`std/nn`, quantized dtypes)                | `BIP033` §9.2, §10.2, §12, `BIP018`                                                                                 | —         |
| WebAssembly follow-ups: `-target wasm-wasi`, `i31ref` small-int boxing, Wasm threads, and retiring hand-emitted Wasm collections | `BIP025-D5`, `BIP025-D8`, `BIP025` §9–§10, `BIP051` §10.1 (after Wasm module-level IR caching)                      | —         |
| Pure-JDK FFM terminal line editing (replacing `jline-terminal-jni`) & optional Multi-Release JAR distribution                    | `BIP018` §3.1, `BIP018-D1`                                                                                          | —         |
| Cross-JAR Babble library imports & `.bameta` serialized `TypedModuleSummary` ABI                                                 | `BIP055-D5`, `BIP055` §10 (after `BIP053`/`BIP054`)                                                                 | —         |
| Deterministic production obfuscation (`babblec -obfuscate`, `-keep` rules, dense synthetic lines, Build ID & `-deobfuscate`)     | [BIP049](06-archived/bip049_debug-info-stack-traces-and-diagnostics.md) §7 (archived), `BIP062` §1.3                | —         |
