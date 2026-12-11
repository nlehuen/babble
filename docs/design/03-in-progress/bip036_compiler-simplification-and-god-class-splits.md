# BIP036: Compiler Simplification, Front-End Data-Model Redesign, and God-Class Splits

|                |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                |
|----------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**        | 036                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                            |
| **Date**       | 2026-11-25                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                     |
| **Status**     | Partially implemented (`BIP036-D1`–`BIP036-D6` settled; `BIP036-P2`/`P4` retired by `BIP039`; `BIP036-I1` (`FileFacts`, `TypingPass`, `DiagnosticSink`, single-source `SlotInference`, `resetPass()` retired), `BIP036-I3` (`HirBuilder` split, later made AST-free by `BIP053-I1`), `BIP036-I5` (`LoweringAnalyzer`/`DispatchTargetDeriver` split & AST-free `TypedTree` wiring via `BIP053-I1`), `BIP036-I6` (effect-layer & extractor splits delivered via `BIP052`, PR #277, and `BIP053-I1`), `BIP036-I7` (`HirEmitter` + `CallEmitter`), `BIP036-P8` partial (`WasmFuncEmitter`/`WasmRuntimeGen`/`WasmCoreEmitter`/`WasmCallEmitter`), and `BIP036-P9` partial (`ScalarReplacePass` + draining `GRANDFATHERED_CEILINGS` to `0` files > 2,000 LOC) all landed; only `BIP036-P8` `WasmObjectSystem` and `BIP036-P9` `AxiomData` (owned by `BIP054-P1`) remain, with the `27` files between `1,500`–`2,000` LOC absorbed into ongoing `periodic-refactor`)                                                                                                                                                                                                                                                                                                                                                                                                                                  |
| **Depends on** | Type-checker simplification (`RM004`, [bip010_type-checker-simplification.md](../06-archived/bip010_type-checker-simplification.md)), unified structured `HIR` optimizer (`RM010`/`RM013`, [bip014_optimization-passes.md](../06-archived/bip014_optimization-passes.md), [bip039_mir-deorbitation.md](../06-archived/bip039_mir-deorbitation.md)), compiler modularity & structural ceilings (`RM012`, [bip027_tackling-complexity-in-the-compiler.md](../06-archived/bip027_tackling-complexity-in-the-compiler.md)), WebAssembly backend (`RM018`, [bip025_compile-to-wasm.md](../04-implemented/bip025_compile-to-wasm.md)), exception handling ([bip028_exception-handling.md](../04-implemented/bip028_exception-handling.md)), `.batest.md` v2 & IR goldens ([bip029_batest-v2-and-ir-goldens.md](../04-implemented/bip029_batest-v2-and-ir-goldens.md)), immutable `def` / mutable `var` ([bip034_immutable-def-and-mutable-var.md](../04-implemented/bip034_immutable-def-and-mutable-var.md)); complemented by [bip052_unified-call-contract-and-effect-checker.md](../04-implemented/bip052_unified-call-contract-and-effect-checker.md), [bip053_unified-capabilities-alias-heap-and-typed-tree.md](../04-implemented/bip053_unified-capabilities-alias-heap-and-typed-tree.md), and [bip054_java-interop-on-a-sound-core.md](../01-drafts/bip054_java-interop-on-a-sound-core.md) |
| **Scope**      | Pure internal refactoring and data-model simplification across `org.babblelang.analysis`, `org.babblelang.backend.jvm`, and `org.babblelang.backend.wasm`: fixing the lifetime/state data model in `TypeChecker` (`resetPass()` retirement) and the effect layer, decomposing multi-responsibility classes (`WasmObjectSystem`, `AxiomData`, etc.), enforcing `ArchitectureBoundaryTestCase`'s universal `<= 2,000`-LOC hard ceiling with zero grandfathered exemptions, and tracking remaining `1,500`–`2,000`-LOC files under `periodic-refactor`. Zero surface-syntax, diagnostic, IR, `.wasm`, or `babble-runtime` behavioral changes.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                     |

---

## 1. Summary & Motivation

### 1.1 Why a structural pause is needed (and what already landed)

When `BIP036` was drafted after `RM018` (`master` at `aeeb1a8`, 106,514 LOC in `src/main/java`), `ArchitectureBoundaryTestCase` only capped a manual 3-file list (`CallSolver`, `HirEmitter`, `EffectChecker`), allowing `TypeChecker`, `MirLowerer`, and `WasmFuncEmitter` to exceed 2,000 LOC.

Since then, almost the entire structural program of `BIP036` has landed alongside `BIP031`–`BIP053`:

* **`BIP039` retired the entire MIR stack** (`org.babblelang.ir.mir.*`, `org.babblelang.opt.mir.*`, `MirEmitter`, `MirSlotAllocator`, `MirAbiBridge` — retiring `BIP036-P2` and `BIP036-P4` completely).
* **`BIP036-I1`, `BIP052`, and `BIP053-I1` completed the front-end & effect-layer redesign:** `TypeChecker.resetPass()` and its 6 shadow maps are retired (`FileFacts`, `TypingPass`, `DiagnosticSink`, single-source `SlotInference`); `BIP052` replaced `CallEffectAnalyzer` and isolated `java.lang.reflect.*` out of effect walking; and `BIP053-I1` deleted `TypedProgram`, `TypingResults`, `EffectBodyWalker`, `EffectAstExtractors`, and `ScpAstExtractor` in favor of AST-free `TypedTree` consumers (`CoreEffectAnalyzer`, `AlgebraicTermExtractor`, `ScpTerminationExtractor`, `LoweringAnalyzer`, `DispatchTargetDeriver`, and `HirBuilder` + its 3 lowerers) — completing `BIP036-I5` and `BIP036-I6` cleanly.
* **`BIP039-I0` and periodic refactors cleared all `> 2,000`-LOC monoliths:** `HirBuilder` (`BIP036-I3`), `HirEmitter` & `CallEmitter` (`BIP036-I7`), `ScalarReplacePass`, `WasmFuncEmitter`, `WasmRuntimeGen`, `WasmCoreEmitter`, `WasmCallEmitter`, and `TypeChecker` collaborators (`ExpressionTyper`, `ExceptionTyper`, `CallableTyper`, `TypeCheckDiagnostics`) have all been split.
* **[`ArchitectureBoundaryTestCase.java`](../../../src/test/java/org/babblelang/tests/ArchitectureBoundaryTestCase.java) now enforces a universal `HARD_MAX_LOC = 2_000` ceiling with zero exemptions** (`GRANDFATHERED_CEILINGS = Map.of()`) across all production `*.java`/`*.g4`/`*.ba` files under `src/main`.

Only two targeted structural splits remain from `BIP036`: extracting `WasmDispatchTableGen` from `WasmObjectSystem` (`BIP036-P8`) and extracting `AxiomParser` from `AxiomData` (`BIP036-P9`, owned by [`BIP054-P1`](../01-drafts/bip054_java-interop-on-a-sound-core.md)). Because the remaining `1,500–2,000`-LOC files are well below the `2,000`-LOC hard ceiling, bringing them below `1,500` LOC is absorbed into ongoing `periodic-refactor` sessions rather than blocking feature milestones.

### 1.2 Quantitative Baseline (Refreshed 2026-12-04: 203,794 LOC across 472 files in `src/main/java`)

Zero files exceed `2,000` LOC (`GRANDFATHERED_CEILINGS` is empty).

#### Remaining `1,500–2,000`-LOC Files (27 files) & Targeted Simplifications

|                                                File                                                 |         LOC |                                                                                                                                                                                                                                                                                                                         Notes / Simplification Opportunity                                                                                                                                                                                                                                                                                                                         |
|-----------------------------------------------------------------------------------------------------|------------:|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| [`AxiomData.java`](../../../src/main/java/org/babblelang/analysis/AxiomData.java)                   |   **1,980** | Split ANTLR axiom parsing & canonical-order checking (`AxiomParser`) from the AST-free model & lookup table (`AxiomData` → add to `AST_FREE_ANALYSIS_CORES`). Delivered by `BIP054-P1` (`BIP036-P9`).                                                                                                                                                                                                                                                                                                                                                                                                                                                                              |
| [`WasmObjectSystem.java`](../../../src/main/java/org/babblelang/backend/wasm/WasmObjectSystem.java) |   **1,898** | Two phases in one class: Phase 1 declares every interface & class layout, Phase 2 emits constructors, vtable hooks, itables, and `init_objects` (`BIP036-P8` → `WasmDispatchTableGen`).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                            |
| Other `1,500–2,000`-LOC files (`25` files, tracked by `periodic-refactor`)                          | 1,508–1,985 | `HirSccpPass` (1,985), `MatchTyper` (1,941), `InlinePass` (1,925), `Interpreter` (1,921), `WasmMemberEmitter` (1,876), `JavaTypeBridge` (1,876), `WasmRuntimeOpsGen` (1,857), `TypeAlgebra` (1,848), `WasmArrayOpsGen` (1,824), `CallSolver` (1,794), `ClassGen` (1,758), `BlockScopes` (1,751), `EffectChecker` (1,749), `CoreEffectAnalyzer` (1,732), `TypeChecker` (1,728), `HirCanonicalPrinter` (1,726), `BytecodeEffectAnalyzer` (1,720), `HirSccpBounds` (1,661), `WasmProgramLinker` (1,588), `MethodEntryEmitter` (1,577), `WasmStringOpsGen` (1,563), `AeGraphBuilder` (1,518), `DispatchTargetDeriver` (1,516), `FieldInitAnalysis` (1,508), `ExpressionTyper` (1,508). |

Test files (`TypeCheckerTestCase.java`, `BatestCoverageReporter.java`) and `BytecodeEffectAnalyzer.analyzeSingleMethod` (deferred to `BIP018-P1`/`P2` per `BIP027-D7`) are explicitly out of scope.

---

## 2. Root-Cause Diagnosis

### 2.1 Why `TypeChecker.java` (and `EffectBodyWalker.java`) accumulate complexity: a data-model problem

Merely slicing methods out of `TypeChecker.java` without fixing its underlying state model leaves a thinner façade over the same mutable blackboard. Four concrete data-model flaws explain the friction:

1. **Struct-of-Arrays keyed by raw ANTLR `ParserRuleContext`:** Because analysis operates directly on generated ANTLR parse-tree nodes (which cannot carry fields or dense IDs), every new language feature (`for`, `is`, overloads, SAM adapters, `try`/`catch`, `match`, `init`) adds external `IdentityHashMap<ParserRuleContext, ...>` fields to `TypeChecker` and `.clear()` lines to `resetPass()`. `LoweringAnalyzer` then copies those facts a second time into `ScopeAnalysis` for `HirBuilder`.
2. **Four distinct lifetimes tangled on one mutable object:** `resetPass()` exists because one class mixes:
   - *Immutable whole-file pre-pass facts* (never cleared): `occurrenceScopes`, `capturedReassigned`, `exportedTypeNodes`, `functionReturns`.
   - *Cross-round converged inference state* (persists across `resetPass()`): `inferredDefs`/`Members`/`Params`, `def`/`member`/`paramWidenings`, `escapingTargets`, `p7Params`.
   - *Per-walk transient scratch & recursion stacks* (wiped every pass): `types`, `declarationTypes`, `inProgress`, `env`, `loopStack`, `inferenceStack`, `inferringResult`, `recursiveFunctions`, `provisionalResults`, `contextual*`, `nextEscapingTargets`, `failedDefs`.
   - *Downstream output facts & separate diagnostic buckets*: `widened`, `callChecks`, `resolvedLiterals`, `forInfos`, `isTargetTypes`, `catchTargetTypes`, SAM maps, overload maps, plus `diagnostics`, `effectDiagnostics`, `warnings`, `demoteDiagnostics`.
3. **Duplicated shadow state across collaborators:** `SlotInference` already owns `SlotCell(value, widenedLine)` for every `def`, member, and parameter, and then copies those values back into **6 shadow maps on `TypeChecker`** (`inferredDefs`, `inferredMembers`, `inferredParams`, `defWidenings`, `memberWidenings`, `paramWidenings`). Similarly, SAM adaptations are split across 3 separate maps (`samTargets`, `forElemSamTargets`, `asSamTargets`) for the same concept.
4. **Star-hub coupling (`new Collaborator(this)`):** Collaborators (`CallSolver`, `SlotInference`, `TypeAnnotations`, `MemberTypes`, `OperatorTypes`, `Narrowing`, `TypedProgram`, `LoweringAnalyzer`, `TypedModuleSummary`, `ExpressionTyper`, `ExceptionTyper`, `CallableTyper`) hold `TypeChecker this` as a service locator and mutable blackboard, making `TypeChecker` the default dumping ground for any shared state.

`EffectBodyWalker.java` exhibited the same pattern before `BIP052` and `BIP053-I1` replaced it with AST-free `CoreEffectAnalyzer` and `EffectFlowState`: dozens of mutable fields on one object mixing immutable callable configuration, control-flow environments, symbolic HOF flow matrices, and accumulated summary output flags.

### 2.2 Historical note on `MirLowerer` (retired by `BIP039`)

*Superseded by [`BIP039`](../06-archived/bip039_mir-deorbitation.md):* `MirLowerer.java` and `MirEmitter.java` were originally targeted by `BIP036-P2` and `BIP036-P4`. `BIP039` subsequently deorbited the entire `org.babblelang.ir.mir` / `org.babblelang.opt.mir` / `MirEmitter` tier in favor of unified structured `HIR` (`HirSccpPass` + dominator-scoped `HirAeGraphPass`), eliminating those files altogether.

### 2.3 Why the Wasm backend grew god classes

`BIP025` reached byte-for-byte Argon parity by growing emitters along the JVM backend's lines before `ArchitectureBoundaryTestCase` enforced a repo-wide 2,000-LOC ceiling: `WasmFuncEmitter`, `WasmRuntimeGen`, `WasmCoreEmitter`, and `WasmCallEmitter` have since been split, leaving `WasmObjectSystem` (`1,898` LOC) as the remaining `BIP036-P8` target. The backend is HIR-only (it imports `org.babblelang.ir.hir.*`, `LoweringTargets`, `PrimitiveKind`, and `CompilationTarget`, never the parser), so this split is independent of the front-end work and of `BIP015`.

---

## 3. Architectural Decisions (`BIP036-D1`–`BIP036-D6`)

* **`BIP036-D1` — Lifetime-separated front-end data model *(implemented via `BIP036-I1`, `BIP052`, `BIP053-I1`)*:** Refactored `TypeChecker` (`BIP036-I1`) around explicit lifetime-scoped model objects (`FileFacts`, single-source-of-truth `SlotInference`, fresh-per-walk `TypingPass`, `DiagnosticSink`); `BIP052` introduced `EffectFlowState` and `BIP053-I1` replaced `TypedProgram`/`TypingResults`/`EffectBodyWalker` with AST-free `TypedTree` (`org.babblelang.analysis.typed`).
* **`BIP036-D2` — Strict 100% behavioral & IR parity:** `BIP036` changes zero Babble syntax, runtime semantics, diagnostic text/`line:column` coordinates, HIR/`wat` canonical goldens, emitted `.wasm` bytes, or `babble-runtime` classes (`RuntimeBoundaryTestCase`).
* **`BIP036-D3` — Cohesive stage/domain collaborators targeting `<= 1,200` LOC:** Every split extracts package-private collaborators along a single named responsibility (never arbitrary `Part1`/`Part2` slicing) with zero public API churn. Newly extracted or refactored classes target `<= 1,200` LOC to leave headroom for future proposals.
* **`BIP036-D4` — Explicit AST→HIR bridge allowlist *(implemented in `BIP039-I0`, tightened by `BIP053-I1`)*:** `BIP053-I1` moved `HirBuilder` and its 3 lowerers onto AST-free `TypedTree`, shrinking `ArchitectureBoundaryTestCase.HIR_BRIDGE_CLASSES` to `BabbleCompiler` alone and keeping every class in `org.babblelang.ir.*`, `org.babblelang.opt.*`, `org.babblelang.backend.*`, and `org.babblelang.analysis.typed.*` strictly AST-free.
* **`BIP036-D5` — Keep `MirLowerer` purely structural *(retired by `BIP039`)*:** `BIP039` retired `org.babblelang.ir.mir.*` and `org.babblelang.opt.mir.*` and moved dominator-scoped `aegraph` rewriting directly onto structured `HIR` (`HirAeGraphPass`).
* **`BIP036-D6` — Repo-wide LOC ceiling & AST/reflection invariants *(amended 2026-12-04)*:** `ArchitectureBoundaryTestCase` enforces universal `HARD_MAX_LOC = 2_000` with zero `GRANDFATHERED_CEILINGS` exemptions (`periodic-refactor` handles the remaining `1,500`–`2,000`-LOC files incrementally rather than blocking feature milestones), `effectCheckerIsolatesReflection` already covers `CoreEffectAnalyzer`, and `BIP054-P1` adds `AxiomData` to `AST_FREE_ANALYSIS_CORES`.

---

## 4. Implementation Plan (`BIP036-I1`, `I3`, `I5`, `I6`, `I7` landed; `BIP036-P2`/`P4` retired; `BIP036-P8` & `BIP036-P9` `AxiomData` remaining)

```mermaid
flowchart LR
    I1["BIP036-I1 (Landed)\nTypeChecker Data Model"] --> I5["BIP036-I5 (Landed via BIP053-I1)\nLoweringAnalyzer on TypedTree"]
    I1 --> I6["BIP036-I6 (Landed via BIP052 + BIP053-I1)\nAST-Free Effect Layer"]
    P8["BIP036-P8 (WasmObjectSystem)\nWasm backend"]
    P9["BIP036-P9 (via BIP054-P1)\nAxiomParser / AxiomData AST-free"]
```

`BIP036-P2` and `BIP036-P4` were retired by `BIP039`; `BIP036-I1` (`FileFacts`/`TypingPass`/`DiagnosticSink`), `BIP036-I3` (`HirBuilder`), `BIP036-I5` (`LoweringAnalyzer`/`DispatchTargetDeriver` on `TypedTree`), `BIP036-I6` (`BIP052` + PR #277 + `BIP053-I1`), `BIP036-I7` (`HirEmitter` and `CallEmitter`), `WasmFuncEmitter`/`WasmRuntimeGen`/`WasmCoreEmitter`/`WasmCallEmitter` (`BIP036-P8` partial), and `ScalarReplacePass` + draining `GRANDFATHERED_CEILINGS` (`BIP036-P9` partial) have all landed. Only `BIP036-P8` (`WasmObjectSystem` → `WasmDispatchTableGen`) and `BIP036-P9`'s `AxiomParser`/`AxiomData` split (owned by `BIP054-P1`) remain; both are independent and ready anytime.

### `BIP036-I1` — `TypeChecker` Data-Model Redesign & Split (1,636 LOC → ~900 LOC; down from 3,852 LOC after Step 1B extractions)

Execute **Step 1A** to fix the data model inside `org.babblelang.analysis` and retire `resetPass()` (most of **Step 1B**'s collaborator extractions have already landed).

```mermaid
flowchart TD
    subgraph Model["Explicit Lifetime Data Models (Step 1A — Remaining)"]
        FF["FileFacts (immutable pre-pass)\noccurrenceScopes, capturedReassigned,\nexportedTypeNodes, functionReturns"]
        SI["SlotInference (single source of truth)\nSlotCells, inferred types, widenings,\nescapingTargets, failedDefs"]
        TP["TypingPass (fresh per walk — kills resetPass)\ntypes, declTypes, inProgress, env,\nloopStack, FunctionInferenceState"]
        TR["TypingResults (downstream output facts)\nwidened, callChecks, resolvedLiterals,\nforInfos, is/catch targets, unified samTargets, overloads"]
        DS["DiagnosticSink\nerrors, effectErrors, warnings, widening notes"]
    end

    subgraph Logic["Cohesive Collaborators (Step 1B — Largely Landed)"]
        TC["TypeChecker (~900 LOC)\nPass pipeline coordinator"]
        ET["ExpressionTyper (1,380 LOC)\nExpression typing + literals"]
        EX["ExceptionTyper (504 LOC)\nBIP028 throw/catch typing & reachability"]
        CT["CallableTyper (1,088 LOC)\nSignatures, SAM flow/demotion, return inference"]
        TD["TypeCheckDiagnostics (459 LOC)\nDiagnostic & widening-note formatting"]
    end

    TC --> FF
    TC --> SI
    TC --> TP
    TC --> DS
    TP --> TR
    TC --> ET
    TC --> CT
    TC --> TD
    ET --> EX
    ET --> CT
```

**Step 1A — Data-model cleanup (remaining):**
1. **Single source of truth in [`SlotInference.java`](../../../src/main/java/org/babblelang/analysis/SlotInference.java):** Query `inferredType(kind, decl)` and `widening(kind, decl)` directly from `SlotCell` instead of mirroring into `TypeChecker`'s 6 shadow maps (`inferredDefs`/`Members`/`Params`, `def`/`member`/`paramWidenings`), and move `escapingTargets`, `nextEscapingTargets`, `p7Params`, and `failedDefs` into `SlotInference`.
2. **`FileFacts.java` (~110 LOC):** Immutable pre-pass value built once via `FileFacts.collect(pass, file)` owning `occurrenceScopes`, `capturedReassigned`, `exportedTypeNodes`, and `functionReturns` (moving `ReturnFinder` here).
3. **`TypingPass.java` (~160 LOC) + `TypingResults.java` (~180 LOC):** Instantiate a fresh `TypingPass` per walk to **delete `resetPass()` completely**. `TypingPass` owns transient walk state (`types`, `declarationTypes`, `inProgress`, `env`, `loopStack`, `functions`, `functionLiterals`, contextual/recursive inference state); `TypingResults` owns the read-only output tables consumed by `TypedProgram` and `LoweringAnalyzer` (`widened`, `resolvedLiterals`, `callChecks`, `isTargetTypes`, `catchTargetTypes`, `forInfos`, overload maps, and unified SAM targets consolidating `samTargets` / `forElemSamTargets` / `asSamTargets`).
4. **`DiagnosticSink.java` (~150 LOC):** Unifies `diagnostics`, `effectDiagnostics`, `warnings`, `demoteDiagnostics` flush/merge alongside `TypeCheckDiagnostics`.

**Step 1B — Collaborator extraction (package-private in `org.babblelang.analysis`) — *largely landed*:**
`ExpressionTyper.java` (1,380 LOC), `CallableTyper.java` (1,088 LOC), `ExceptionTyper.java` (504 LOC), and `TypeCheckDiagnostics.java` (459 LOC) have already been extracted from `TypeChecker.java` (shrinking it from 3,852 → 1,636 LOC). Completing **Step 1A** above finishes retiring `resetPass()` and trims `TypeChecker.java` below 1,200 LOC.

---

### `BIP036-P2` — `MirLowerer` Decomposition *(Retired by `BIP039`)*

*Retired:* [`BIP039`](../06-archived/bip039_mir-deorbitation.md) deorbited `org.babblelang.ir.mir.*` completely, deleting `MirLowerer` and its collaborators in favor of unified structured `HIR`.

---

### `BIP036-I3` — `HirBuilder` AST→HIR Bridge Decomposition *(Landed in `BIP039-I0`)*

*Landed:* `HirBuilder.java` (1,995 → 1,190 LOC) was decomposed into `HirBuilder`, `HirDeclLowerer`, `HirCallLowerer`, and `HirMatchLowerer`, all registered in `ArchitectureBoundaryTestCase.HIR_BRIDGE_CLASSES` (`BIP036-D4`).

---

### `BIP036-P4` — `MirEmitter` Stage Split *(Retired by `BIP039`)*

*Retired:* [`BIP039`](../06-archived/bip039_mir-deorbitation.md) deleted `MirEmitter`, `MirSlotAllocator`, and `MirAbiBridge`, promoting JVM-category-segregated slot coloring into `HirSlotAllocator` for `HirEmitter`.

---

### `BIP036-I5` — `LoweringAnalyzer` Publisher Split & AST-Free `TypedTree` Wiring *(Landed via `DispatchTargetDeriver` + `BIP053-I1`)*

*Landed:* `DispatchTargetDeriver.java` was extracted from `LoweringAnalyzer.java`, and `BIP053-I1` retired `TypedProgram`/`TypingResults` and switched both `LoweringAnalyzer` and `DispatchTargetDeriver` onto AST-free `TypedTree` (`org.babblelang.analysis.typed`), locking both in `ArchitectureBoundaryTestCase.AST_FREE_ANALYSIS_CORES`.

---

### `BIP036-I6` — Effect-Layer Data-Model Cleanup & Split *(Landed via `BIP052`, PR #277, and `BIP053-I1`)*

> **Delivered & superseded:** `BIP052` (`BIP052-I1`–`I6`) retired `CallEffectAnalyzer`, `JavaCallResultOrigins`, `StoredValueEscapes`, and `BranchValueJoins`, extracted AST-free and reflection-free `EffectFlowState`, `EffectEscapeRules`, `CallContract`, `CallTransfer`, and `CallbackTransfer`, and isolated `java.lang.reflect.*` out of effect walking. PR #277 split `ScpAstExtractor` out of `EffectAstExtractors`, and `BIP053-I1` then deleted `EffectBodyWalker`, `EffectAstExtractors`, and `ScpAstExtractor` completely in favor of AST-free `TypedTree` consumers (`CoreEffectAnalyzer`, `AlgebraicTermExtractor`, `ScpTerminationExtractor`), all locked in `ArchitectureBoundaryTestCase.AST_FREE_ANALYSIS_CORES` and `effectCheckerIsolatesReflection`.

---

### `BIP036-I7` — JVM Backend Emitter Trim *(Landed)*

1. **[`CallEmitter.java`](../../../src/main/java/org/babblelang/backend/jvm/CallEmitter.java) *(landed)*:** Extracted `CoreCollectionEmitter.java`, `OverloadAndSpreadEmitter.java`, and `JavaCallEmitter.java`, bringing `CallEmitter.java` from 2,186 → 1,242 LOC.
2. **[`HirEmitter.java`](../../../src/main/java/org/babblelang/backend/jvm/HirEmitter.java) *(landed in `BIP039-I0`)*:** Extracted `FrameVarEmitter.java` and `MethodEntryEmitter.java`, bringing `HirEmitter.java` from 1,836 → 1,351 LOC.

---

### `BIP036-P8` — Wasm Backend Split (`WasmObjectSystem` 1,898 LOC remaining; `WasmFuncEmitter`, `WasmRuntimeGen`, `WasmCoreEmitter`, `WasmCallEmitter` splits landed)

All new classes are package-private in `org.babblelang.backend.wasm`, follow the existing `WasmMemberEmitter` / `WasmMatchEmitter` sibling pattern, and stay ASM-free (`wasmBackendFreeOfAsm`) and AST-free. Byte-identical `.wasm` output is checked by `WasmBatestTestCase`'s `wat` goldens and Argon's `scene.ppm`.

*Already landed:*
* `WasmFuncEmitter.java` via `WasmVarAndDefEmitter.java` and `WasmControlAndTypeEmitter.java`.
* `WasmRuntimeGen.java` via `WasmNumericRuntimeGen.java`, `WasmValueRuntimeGen.java`, `WasmRuntimeOpsGen.java`, `WasmListOpsGen.java`, `WasmMapSetOpsGen.java`, and `WasmRangeOpsGen.java`.
* `WasmCoreEmitter.java` via `WasmLoopEmitter.java` and `WasmCollectionEmitter.java`.
* `WasmCallEmitter.java` via `WasmOverloadEmitter.java` and `WasmTrampolineEmitter.java`.

*Remaining split:*
1. **From [`WasmObjectSystem.java`](../../../src/main/java/org/babblelang/backend/wasm/WasmObjectSystem.java) (1,898 LOC → ~900 LOC):** Extract **`WasmDispatchTableGen.java`** for Phase 2 (constructors, generic constructor trampolines, member hooks, itable thunks, `init_objects`), leaving Phase 1 layout declaration, `IfaceInfo`/`ClassInfo`, and interface-bitset `is` / intersection tests.

---

### `BIP036-P9` — `AxiomData` AST Isolation & Ceiling Policy (`ScalarReplacePass` & `GRANDFATHERED_CEILINGS` drain landed; `AxiomParser` owned by `BIP054-P1`)

1. **Split [`AxiomData.java`](../../../src/main/java/org/babblelang/analysis/AxiomData.java) (1,980 LOC, delivered by [`BIP054-P1`](../01-drafts/bip054_java-interop-on-a-sound-core.md)):**
   - Extract **`AxiomParser.java`** (ANTLR parsing + canonical-order validation) so **`AxiomData.java`** becomes **100% AST-free** and joins `AST_FREE_ANALYSIS_CORES`.
2. **[`ScalarReplacePass.java`](../../../src/main/java/org/babblelang/opt/hir/ScalarReplacePass.java) *(landed in `BIP039-I0`)*:** `RecordLayout.java`, `RecordBetaReducer.java`, and `UnboxedBorrowSpecializer.java` have already been extracted.
3. **Ceiling policy (`BIP036-D6`, amended 2026-12-04):**
   - `ArchitectureBoundaryTestCase.GRANDFATHERED_CEILINGS` is already empty (`Map.of()`) under universal `HARD_MAX_LOC = 2_000`, and `effectCheckerIsolatesReflection` already covers `CoreEffectAnalyzer`.
   - `BIP054-P1` adds `AxiomData` to `AST_FREE_ANALYSIS_CORES`.
   - The remaining `25` files sitting between `1,500` and `2,000` LOC are absorbed into ongoing `periodic-refactor` sessions rather than holding back a blocking milestone.

---

## 5. Historical Bridge to `BIP015`

*Note (2026-12-04):* [`BIP053-I1`](../04-implemented/bip053_unified-capabilities-alias-heap-and-typed-tree.md) already confined the ANTLR4 parse tree to the front end (`TypedTree` sits between `TypeChecker` and all five analyzers plus `HirBuilder`, with `BIP053-I2` cutting the remaining transitive `Type → TypeNode` edge and `BIP054-P1` isolating `AxiomData`). That completes `BIP015` §1.1's layering directly and removes the motivation for `BIP015` Option 2.

---

## 6. Verification & Exit Criteria

**After every remaining phase (`BIP036-P8`, `BIP036-P9` via `BIP054-P1`):**
1. `mvn test -PO2 -Dtest=ArchitectureBoundaryTestCase,RuntimeBoundaryTestCase`
2. Targeted fast unit suites for the touched subsystem (`AxiomsTestCase` for `BIP054-P1`; `WasmCompilerTestCase`, `WasmWriterTestCase`, `WasmBatestTestCase` for `BIP036-P8`).
3. `mvn -q test -PO2 -Dtest=BatestTestCase` (4-way behavioral & canonical `HIR` golden parity across `interpret`, `-O0`, `-O1`, `-O2`).

**Milestone exit criteria (before opening PR):**
1. Full `mvn -B package -PO2` green across all 4 JVM modes (`interpret`, `-O0`, `-O1`, `-O2`, with `HirVerifier` and ASM `CheckClassAdapter`) and the Wasm suite (`wasm-js -O1`/`-O2` with Node.js 24+ on `PATH`).
2. Full 4-JVM 7-scope `mvn -q verify -Pbatest` green (`>= 80.0%` line and branch coverage across all 7 scopes, `0` divergences).
3. `ArchitectureBoundaryTestCase` enforces universal `<= 2,000` LOC with zero `GRANDFATHERED_CEILINGS`, `AxiomData` in `AST_FREE_ANALYSIS_CORES`, and `WasmObjectSystem` split cleanly into `WasmDispatchTableGen`.
4. `examples/raytracer/raytracer_ppm.ba` renders `examples/raytracer/assets/scene.ppm` byte-for-byte identically on the JVM and through `-target wasm-js`.
5. `-format -check examples src/main/java/org/babblelang/axioms` passes.
