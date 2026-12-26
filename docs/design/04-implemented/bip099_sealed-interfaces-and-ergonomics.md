# BIP099: Sealed Interfaces, Capability & Bounds Ergonomics, and Diagnostic Hygiene

|                   |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                             |
|-------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**           | 099                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |
| **Date**          | 2026-12-26                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  |
| **Status**        | Implemented (`BIP099-D1`–`BIP099-D9`, `BIP099-I1`–`BIP099-I5`)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                              |
| **Depends on**    | Grammar consistency ([bip069_grammar-consistency-and-readability.md](bip069_grammar-consistency-and-readability.md)), unified diagnostics ([bip062_diagnostics-stack-traces-and-debug-info.md](bip062_diagnostics-stack-traces-and-debug-info.md)), and pure-Babble syntax/LSP ([bip086_babble-lsp-and-wasm.md](bip086_babble-lsp-and-wasm.md))                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                             |
| **Amends**        | Pattern matching ([bip038_pattern-matching.md](bip038_pattern-matching.md)), scalar bounds ([bip047_scalar-bounds.md](bip047_scalar-bounds.md)), 2×3 capabilities ([bip053_unified-capabilities-alias-heap-and-typed-tree.md](bip053_unified-capabilities-alias-heap-and-typed-tree.md)), and numerical/narrowing ergonomics ([bip077_numerical-ergonomics-codegen-and-stdlib.md](bip077_numerical-ergonomics-codegen-and-stdlib.md))                                                                                                                                                                                                                                                                                                                                                                                                                                                                       |
| **Scope**         | Addresses nine concrete language, type/capability-checking, diagnostic, and build-tooling rough edges surfaced while writing pure-Babble compiler code in `babble-syntax` (`BIP095`): same-module closed `sealed interface` ADTs (exhaustiveness, subtraction, generic specialization, greatest-fixpoint `ModalKindTable` immutability/`Send`/`Sync`, and JVM `PermittedSubclassesAttribute`); bidirectional capability pushdown into `if`/`match`/`otherwise` branches; borrow-covariant branch checking and explicit `shared` capability mismatch display; two-tier `BIP032`-sound `var` field flow-narrowing; bounded-scalar branch-refinement propagation and same-base `join`; `list of T?` vs `list? of T` diagnostic `help:` hints; stopping `Type.ERROR` from poisoning `EffectChecker` determinism; deduplicating transitive AOT module errors; and enabling `--deny-warnings` on `babble-syntax`. |
| **Compatibility** | Strictly additive and ergonomics-improving: `sealed` is a contextual keyword immediately preceding `interface` (existing identifiers named `sealed` stay valid); previously rejected sound programs (`sealed interface` exhaustive matches, temporary `mut unique` + `const shared` branch returns, borrow-covariant `if`/`match` locals, `var` field narrowing, bounded-scalar `if` locals) now type-check cleanly; existing valid code stays valid.                                                                                                                                                                                                                                                                                                                                                                                                                                                       |

---

## 1. Motivation

Dogfooding Babble on thousands of lines of pure-Babble static analysis code (`babble-syntax` under `BIP095`) surfaced nine concrete friction points across three layers:

1. **Type & capability system:**
   - Open `interface ()` hierarchies cannot represent closed algebraic data types (ADTs), forcing catch-all `else` arms on every `match` over AST/type/pattern nodes and preventing missing-variant errors when new nodes are added.
   - Mixing a fresh temporary `mut unique` literal (e.g. `list of long ()`) with a `const shared` branch inside a `: shared ...` target joins bottom-up to `const borrowed` (`BIP053` §4.3.3) and fails transfer even though each branch individually satisfies `const shared`.
   - Control-flow expressions (`if`, `match`, `otherwise`, loops) check branches against an expected `const` type using invariant `subsumes(...)` instead of `subsumesBorrow(...)`, rejecting `list(shared T)` against `list(borrowed T)` on annotated locals (`def xs: list of T = if ...`), while `Type.formatTypeArg` hides `shared`, printing the backwards-looking `expected list(borrowed T), got list(T)`.
   - `BIP077-D2` narrows only `def` field chains, requiring boilerplate `def tmp = b.initExpr; if tmp != null` for `var` fields even through `const shared` receivers or mutation-free straight-line code.
   - `StaticScalarBounds.evalBoundsRec` ignores condition/pattern refinements on `if`/`match`, and synthesis-mode branch joins widen `join(int, int(0..255))` back to `int`.
2. **Syntax ergonomics:**
   - `BIP069-D5`'s local `?` (`list? of T` vs `list of T?`) silently parses a habitual `list of long?` as a non-nullable list of nullable elements, producing opaque downstream `E0234`/`E0201` errors without suggesting `list? of long`.
3. **Compiler diagnostics & build tooling:**
   - Unresolved identifiers (`Type.ERROR`) hit `CoreEffectAnalyzer`'s `Type.ANY` branch, setting `accum.deterministic = false` and firing cascading `E0302` determinism errors on every enclosing function.
   - `BabbleScriptEngine` does not cache failed modules within a compilation pass and `EngineDiagnostics.report` only checks `importLoadFailed()` in `PLAIN` mode, printing one leaf error once per transitive importer.
   - `babble-syntax` and `babble-lsp` precompilation did not pass `--deny-warnings`, allowing 5 warnings to drift in `babble-format`.

---

## 2. Settled Design Decisions (`BIP099-D1`–`BIP099-D9`)

### 2.1 `BIP099-D1`: Contextual `sealed interface` Syntax & Same-Module Closure

- **Syntax:** Contextual `sealed` immediately before `interface` (LL(2), zero reserved-keyword additions):

  ```babble
  export def Expr = sealed interface (
      def span: Span
  )
  export def IntLit = record (value: long, span: Span) implements Expr
  export def Binary = record (left: Expr, right: Expr, span: Span) implements Expr
  ```
- **Closure rule:** A `sealed interface S` is closed within its declaring module (Kotlin/Scala style). Its direct `permittedSubtypes` are all classes, records, enums, and nested `sealed interface`s in the same module that directly `implements` or `extends` `S`, recorded in declaration order on `TypeDescriptor.permittedSubtypes` and preserved across `ModuleInterface` / `detachAst()`.

### 2.2 `BIP099-D2`: Sealed Soundness Invariants & Mode Crossing

To preserve `BIP032` soundness across modules and pattern matching:
1. **Same-module only:** Implementing or extending a `sealed interface` from another module is rejected (`E0122`).
2. **No open sub-interfaces:** An interface extending a `sealed interface` must itself be `sealed` (`E0122`).
3. **No local or anonymous subtypes of top-level sealed interfaces:** Anonymous `class () implements S (...)` and function-local classes/records cannot implement a top-level `sealed interface S` (`E0122`), ensuring every variant has a nameable type.
4. **Export completeness:** Every direct subtype of an `export`ed `sealed interface` must also be `export`ed (`E0125`), ensuring external callers can write exhaustive matches.
5. **No SAM adaptation:** Lambda-to-interface SAM adaptation is disallowed when the target interface is `sealed`, preventing unenumerated runtime implementations.
6. **Generic specialization & subtraction:** `MatchExhaustiveness.permittedSubtypes(Type)` substitutes the scrutinee's type arguments into each permitted subtype via parent-type unification and prunes subtypes whose parent instantiation is incompatible with the scrutinee. `TypeAlgebra.subtractType` expands `sealed interface`s into their permitted subtypes for flow-narrowing in `if x is A then ... else ...` and `match` fallthrough.
7. **Greatest-fixpoint `ModalKindTable`:** A non-empty `sealed interface` crosses `CONTENTION` (`isDeeplyImmutable`) and `PORTABILITY` (`Send`/`Sync`) iff all its permitted subtypes do, computed via `ModalKindTable`'s existing greatest-fixpoint cycle guard so recursive immutable ADTs (`Binary(left: Expr, right: Expr)`) are deeply immutable without capability boilerplate.
8. **JVM bytecode:** Top-level `sealed interface`s with top-level subtypes in the same package emit JDK `PermittedSubclassesAttribute` in `InterfaceGen`, passing `ClassFile.verify`.

### 2.3 `BIP099-D3`: Bidirectional Capability Pushdown into Branches

Amends `BIP053` §4.3.3 for **checking mode** (transfer-target positions with an explicit expected capability `dstCap`: `return`, annotated `def`/`var`, field init, assignment RHS, `.at()` write, call argument, collection/tuple element):
- `CoreEffectAnalyzer.evalForTransfer` pushes `dstCap` through block tails, `if`/`else`, `match` arms/`else`, and `otherwise` branches, running `checkTransfer` independently on each live branch.
- Fresh temporary `mut unique` branches (`sourceBinding == null`) freeze to `const shared` (or transfer to `const unique`) inside their own branch snapshot, while named `mut unique` locals still require explicit `freeze(...)` and `const borrowed` branches still fail transfer with the span pointing directly at the offending branch.
- **Synthesis mode** (unannotated locals and unannotated function returns) keeps `Capability.join` (`const borrowed`, `BIP053-D15`).

### 2.4 `BIP099-D4`: Borrow-Covariant Branch Checking & Explicit `shared` Mismatch Display

- `BIP053-D4`'s uniform defaults for `PARAM`, `RETURN`, and `ANNOTATED_LOCAL` are preserved.
- `TypeChecker` threads `boolean borrowExpected` from every `const` expectation site through blocks, `if`, `match`, `otherwise`, `try`, and loops so branch subsumption uses `subsumesBorrow(...)` rather than invariant `subsumes(...)`.
- When `CallableTyper.reportTypeMismatch` diagnoses a mismatch involving differing type-argument capabilities (e.g. `CONST_BORROWED` vs `CONST_SHARED` or `MUT_SHARED`), both `expected` and `actual` display `shared` explicitly (e.g. `expected list(borrowed T), got list(shared T)`), while non-capability diagnostics stay unchanged.

### 2.5 `BIP099-D5`: Two-Tier `BIP032`-Sound `var` Field Flow-Narrowing

Amends `BIP077-D2` to support `var` fields on concrete Babble types (`class`, `object`) in two sound tiers:
- **Tier 1 (unconditional):** When the root binding is `const shared` or `const unique` (or deeply immutable), `BIP053` §4.8 Invariant $\mathcal{I}$ guarantees no live `mut` reference can reach the graph; `var` field narrowings behave like `def` field chains and are only evicted if the root `var` variable is reassigned.
- **Tier 2 (flow-sensitive with alias-safe eviction):** For `const borrowed` or `mut` roots, `TypeEnv.PathKey` records `hasVarStep = true`:
- Field assignments `_.f = ...` call `env.evictVarField(f)` (covering aliased receivers).
- Potentially-mutating calls (`io`, `mut` receiver, any `mut` argument, interface/closure/Java/unknown calls) evict all `hasVarStep` narrowings *after* argument evaluation (`if b.initExpr != null then (use(b.initExpr))` works!). Calls statically proven mutation-free on heap `var` fields (core scalar conversions, non-`io`/non-`mut` top-level/static/method Babble calls taking only `const` args, or calls inside a pure `const` function with zero `mut` bindings/captures in scope) preserve Tier 2 narrowings.
- Loops pre-evict `hasVarStep` narrowings affected by writes/mutating calls in the loop body; nested closures evict outer `hasVarStep` narrowings on entry.

### 2.6 `BIP099-D6`: Bounded-Scalar Branch Refinement & Same-Base `join`

Refines `BIP047-D4`:
- `StaticScalarBounds.evalBoundsRec` applies condition/pattern refinements when recursively evaluating `AstExpr.If`, `AstExpr.Match`, and `AstExpr.NullCoalesce`, skipping dead (`Type.NOTHING`) branches.
- `TypeAlgebra.join` joins two same-base `Type.BoundedScalar`s via `IntBounds.join` instead of producing a union.
- Synthesis-mode `if`/`match` joins refine unrefined discrete scalar branches via `evalBounds` whenever a sibling branch carries a `Type.BoundedScalar` of the same base.

### 2.7 `BIP099-D7`: `list? of T` vs `list of T?` Diagnostic Hints

Keeps `BIP069-D5`'s local `?` syntax and adds `DiagnosticHints.nullableGenericArgHint` on `E0234` (`Impossible null comparison`), `E0201` (`expected <generic of T?>, got null`), and `W0004` (non-nullable `?.` / `otherwise`), suggesting `'list? of T'` when a non-nullable generic carries nullable type arguments.

### 2.8 `BIP099-D8`: Error Recovery in `EffectChecker`

`Type.ERROR` represents an already-diagnosed front-end error and must never poison effect inference (`accum.deterministic`, `accum.hermetic`, `accum.nothrow`, `accum.terminating`). `CoreEffectAnalyzer`, `CallTargetResolver`, and sibling analyzers treat `Type.ERROR` receivers/callees/references as pure recovery values while still evaluating argument subexpressions.

### 2.9 `BIP099-D9`: Transitive AOT Error Deduplication & `--deny-warnings` Hygiene

- `BabbleScriptEngine` memoizes failed modules per compilation pass under `moduleLock` so diamond/fan-in module graphs never re-parse or re-report the same leaf error.
- `AnalysisException` / `ScopeAnalysis` distinguish already-reported imported module failures from missing-file errors (`E0110`), and `EngineDiagnostics.report` suppresses duplicate printing of already-reported import cascades across `RICH`, `JSON`, and `PLAIN` formats.
- `BabbleSyntaxBuildTool` enables `EngineDiagnostics.DENY_WARNINGS = true`, keeping `babble-syntax` warning-free (remaining legacy `!` warnings in `babble-lsp` are tracked separately under `BIP095`).

---

## 3. Implementation Phases (`BIP099-I1`–`BIP099-I5`)

- **`BIP099-I1` (Diagnostics & Build Tooling Hygiene):** `Type.ERROR` pure recovery in `EffectChecker` (`BIP099-D8`), transitive AOT error deduplication (`BIP099-D9`), `list of T?` `help:` hints (`BIP099-D7`), fixing the `babble-format` warnings, and enabling `--deny-warnings` in `BabbleSyntaxBuildTool`.
- **`BIP099-I2` (Borrow-Covariant Branches, Capability Display, & Capability Pushdown):** `borrowExpected` propagation across `if`/`match`/`otherwise`/loops/try/blocks, explicit `shared` capability mismatch display (`BIP099-D4`), and `CoreEffectAnalyzer.evalForTransfer` branch capability pushdown (`BIP099-D3`).
- **`BIP099-I3` (Sound `var` Field Narrowing & Bounded-Scalar Joins):** Two-tier `BIP032`-sound `var` field narrowing (`BIP099-D5`), and `StaticScalarBounds` + `TypeAlgebra.join` bounded-scalar branch precision (`BIP099-D6`).
- **`BIP099-I4` (`sealed interface` ADTs in Core & Backends):** Contextual `sealed interface` parser/AST (`BIP099-D1`), `SealedInterfaceChecks`, `MatchExhaustiveness` + generic specialization + subtraction, greatest-fixpoint `ModalKindTable`, and JVM `PermittedSubclassesAttribute` / Wasm / Interpreter lowering (`BIP099-D2`).
- **`BIP099-I5` (Multi-Engine Parity & Docs):** Mirror `sealed interface` in `babble-syntax`, `babble-format`, `babble-lsp`, `examples/babblebabble`, and `formal/`; update `docs/GRAMMAR.md`, `README.md`, `AGENTS.md`, `docs/ARCHITECTURE.md`, and `.agents/skills/babble-language/`.
