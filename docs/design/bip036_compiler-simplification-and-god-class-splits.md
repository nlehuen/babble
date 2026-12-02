# BIP036: Compiler Simplification, Front-End Data-Model Redesign, and God-Class Splits

|                |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |
|----------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**        | 036                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                     |
| **Date**       | 2026-11-25                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                              |
| **Status**     | Partially implemented (`BIP036-D1`–`BIP036-D6` settled; `BIP036-P2`/`P4` retired by `BIP039`; `BIP036-I1` (`FileFacts`, `TypingPass`, `TypingResults`, `DiagnosticSink`, single-source `SlotInference`, `resetPass()` retired), `BIP036-I3` (`HirBuilder`), `BIP036-I7` (`HirEmitter` + `CallEmitter`), `BIP036-P5` (`LoweringAnalyzer` split), `BIP036-P6` (`EffectBodyWalker`/`CallEffectAnalyzer` delivered by `BIP052`), `BIP036-P8` (`WasmFuncEmitter`/`WasmRuntimeGen`/`WasmCoreEmitter`/`WasmCallEmitter` splits), `BIP036-P9` (`ScalarReplacePass` + draining `GRANDFATHERED_CEILINGS` to `0` files > 2,000 LOC) landed; `BIP036-P5` `TypingResults` wiring, `BIP036-P6` (`EffectAstExtractors`), `BIP036-P8` `WasmObjectSystem`, and `BIP036-P9` `AxiomData` + `<= 1,500`-LOC lock-in remain planned)                                                                                                                                                          |
| **Depends on** | Type-checker simplification (`RM004`, [bip010_type-checker-simplification.md](bip010_type-checker-simplification.md)), unified structured `HIR` optimizer (`RM010`/`RM013`, [bip014_optimization-passes.md](bip014_optimization-passes.md), [bip039_mir-deorbitation.md](bip039_mir-deorbitation.md)), compiler modularity & structural ceilings (`RM012`, [bip027_tackling-complexity-in-the-compiler.md](bip027_tackling-complexity-in-the-compiler.md)), WebAssembly backend (`RM018`, [bip025_compile-to-wasm.md](bip025_compile-to-wasm.md)), exception handling ([bip028_exception-handling.md](bip028_exception-handling.md)), `.batest.md` v2 & IR goldens ([bip029_batest-v2-and-ir-goldens.md](bip029_batest-v2-and-ir-goldens.md)), immutable `def` / mutable `var` ([bip034_immutable-def-and-mutable-var.md](bip034_immutable-def-and-mutable-var.md)); prepares clean seams for [bip015_ast-in-the-front-end.md](bip015_ast-in-the-front-end.md) Option 2 |
| **Scope**      | Pure internal refactoring and data-model simplification across `org.babblelang.analysis`, `org.babblelang.compiler`, and `org.babblelang.wasm`: fixing the lifetime/state data model in `TypeChecker` (`resetPass()` retirement) and `EffectBodyWalker`, decomposing the remaining `> 1,500`-LOC multi-responsibility classes (`EffectBodyWalker`, `CallEffectAnalyzer`, `EffectAstExtractors`, `WasmObjectSystem`, `AxiomData`, etc.), and tightening `ArchitectureBoundaryTestCase`'s universal `<= 2,000`-LOC ceiling (now with zero grandfathered exemptions) to a universal `<= 1,500`-LOC ceiling across `src/main/java`. Zero surface-syntax, diagnostic, IR, `.wasm`, or `babble-runtime` behavioral changes.                                                                                                                                                                                                                                                   |

---

## 1. Summary & Motivation

### 1.1 Why a structural pause is needed (and what already landed)

When `BIP036` was drafted after `RM018` (`master` at `aeeb1a8`, 106,514 LOC in `src/main/java`), `ArchitectureBoundaryTestCase` only capped a manual 3-file list (`CallSolver`, `HirEmitter`, `EffectChecker`), allowing `TypeChecker`, `MirLowerer`, and `WasmFuncEmitter` to exceed 2,000 LOC.

Since then, several major structural improvements have already landed alongside `BIP031` (ranges), `BIP037` (test hygiene), `BIP038` (`match`), `BIP039` (MIR deorbitation), `BIP040` (`init` constructors), and `BIP041` (`-crib`):

* **`BIP039` retired the entire MIR stack** (`org.babblelang.ir.mir.*`, `org.babblelang.opt.mir.*`, `MirEmitter`, `MirSlotAllocator`, `MirAbiBridge` — retiring `BIP036-P2` and `BIP036-P4` completely).
* **`BIP039-I0` and periodic refactors cleared all `> 2,000`-LOC monoliths and several `BIP036` targets:** `HirBuilder` (`BIP036-I3`, 1,995 → 1,193 LOC via `HirDeclLowerer`, `HirCallLowerer`, `HirMatchLowerer`, registered in `HIR_BRIDGE_CLASSES`), `HirEmitter` (1,836 → 1,351 LOC via `FrameVarEmitter`, `MethodEntryEmitter`) and `CallEmitter` (`BIP036-I7`, 2,186 → 1,242 LOC via `CoreCollectionEmitter`, `OverloadAndSpreadEmitter`, `JavaCallEmitter`), `ScalarReplacePass` (1,369 → 1,239 LOC via `RecordLayout`, `RecordBetaReducer`, `UnboxedBorrowSpecializer`), `LoweringAnalyzer` (1,756 → 950 LOC via `DispatchTargetDeriver`), `WasmFuncEmitter` (2,360 → 1,341 LOC via `WasmVarAndDefEmitter`, `WasmControlAndTypeEmitter`), `WasmRuntimeGen` (1,628 → 1,186 LOC via `WasmNumericRuntimeGen`, `WasmValueRuntimeGen`, `WasmRuntimeOpsGen`), `WasmCoreEmitter` (2,463 → 984 LOC via `WasmLoopEmitter`, `WasmCollectionEmitter`), `WasmCallEmitter` (2,323 → 1,220 LOC via `WasmOverloadEmitter`, `WasmTrampolineEmitter`), and `TypeChecker` collaborator extractions (`ExpressionTyper`, `ExceptionTyper`, `CallableTyper`, `TypeCheckDiagnostics`, bringing `TypeChecker.java` from 3,852 → 1,812 LOC).
* **[`ArchitectureBoundaryTestCase.java`](../../src/test/java/org/babblelang/tests/ArchitectureBoundaryTestCase.java) now enforces a universal `HARD_MAX_LOC = 2_000` ceiling with zero exemptions** (`GRANDFATHERED_CEILINGS = Map.of()`) across all production `*.java`/`*.g4`/`*.ba` files under `src/main`.

What remains is the highest-leverage core of `BIP036`: retiring `TypeChecker.resetPass()` via explicit lifetime-separated data models (`BIP036-I1` Step 1A, plus `BIP036-P5` `TypingResults` wiring), breaking up the remaining multi-responsibility `1,500–2,000`-LOC classes (`EffectBodyWalker`, `CallEffectAnalyzer`, `EffectAstExtractors` in `BIP036-P6`; `WasmObjectSystem` in `BIP036-P8`; `AxiomData` in `BIP036-P9`), and tightening the repo-wide ceiling from `2,000` to `<= 1,500` LOC ahead of [`BIP015`](bip015_ast-in-the-front-end.md) Option 2 and [`BIP033`](bip033_tensors.md).

### 1.2 Quantitative Baseline (Refreshed: 177,134 LOC across 409 files in `src/main/java`)

Zero files exceed `2,000` LOC (`GRANDFATHERED_CEILINGS` is empty).

#### Remaining `1,500–2,000`-LOC Files (23 files) & Targeted Simplifications

|                                                File                                                |         LOC |                                                                                                                                                                                                                                                                                              Notes / Simplification Opportunity                                                                                                                                                                                                                                                                                               |
|----------------------------------------------------------------------------------------------------|------------:|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| [`EffectAstExtractors.java`](../../src/main/java/org/babblelang/analysis/EffectAstExtractors.java) |   **1,988** | Fuses two unrelated AST extractors: pure/mutating algebraic term extraction and polynomial SCP termination extraction (`ScpWalker`) (`BIP036-P6`).                                                                                                                                                                                                                                                                                                                                                                                                                                                                            |
| [`EffectBodyWalker.java`](../../src/main/java/org/babblelang/analysis/EffectBodyWalker.java)       |   **1,972** | Mutable control-flow, alias/loop/try state, symbolic HOF matrices, and summary accumulators tangled on one mutable object; still imports `java.lang.reflect.*` directly (`BIP036-P6`).                                                                                                                                                                                                                                                                                                                                                                                                                                        |
| [`WasmObjectSystem.java`](../../src/main/java/org/babblelang/wasm/WasmObjectSystem.java)           |   **1,965** | Two phases in one class: Phase 1 declares every interface & class layout, Phase 2 emits constructors, vtable hooks, itables, and `init_objects` (`BIP036-P8`).                                                                                                                                                                                                                                                                                                                                                                                                                                                                |
| [`AxiomData.java`](../../src/main/java/org/babblelang/analysis/AxiomData.java)                     |   **1,949** | Split ANTLR axiom parsing & canonical-order checking (`AxiomParser`) from the AST-free model & lookup table (`AxiomData` → add to `AST_FREE_ANALYSIS_CORES`), shrinking `BIP015` Option 2 surface area (`BIP036-P9`).                                                                                                                                                                                                                                                                                                                                                                                                         |
| [`CallEffectAnalyzer.java`](../../src/main/java/org/babblelang/analysis/CallEffectAnalyzer.java)   |   **1,868** | Fuses core-collection/array effects, Java call reflection & SAM propagation, Babble HOF symbolic instantiation & forwarding, and exclusivity checking (`BIP036-P6`).                                                                                                                                                                                                                                                                                                                                                                                                                                                          |
| [`TypeChecker.java`](../../src/main/java/org/babblelang/analysis/TypeChecker.java)                 |   **1,812** | Down from 3,852 LOC after extracting `ExpressionTyper` (1,424), `CallableTyper` (1,088), `ExceptionTyper` (512), and `TypeCheckDiagnostics` (538), but still retains `resetPass()` and tangled pass lifetimes (`BIP036-I1` Step 1A).                                                                                                                                                                                                                                                                                                                                                                                          |
| Other `1,500–2,000`-LOC files (`17` files)                                                         | 1,534–1,979 | `HirSccpPass` (1,979), `EffectChecker` (1,948), `CallSolver` (1,944), `TypeAlgebra` (1,934), `InlinePass` (1,912), `Interpreter` (1,905), `MatchTyper` (1,893), `JavaTypeBridge` (1,875), `WasmArrayOpsGen` (1,803), `WasmRuntimeOpsGen` (1,751), `WasmMemberEmitter` (1,725), `BytecodeEffectAnalyzer` (1,719), `HirCanonicalPrinter` (1,678), `BlockScopes` (1,659), `WasmStringOpsGen` (1,558), `HirSccpBounds` (1,542), `ClassGen` (1,534) — trim or split as needed before `BIP036-P9` locks in `<= 1,500` LOC (or keep `<= 1,500` on refactored modules while keeping `HARD_MAX_LOC` aligned with `periodic-refactor`). |

Test files (`TypeCheckerTestCase.java`, `BatestCoverageReporter.java`) and `BytecodeEffectAnalyzer.analyzeSingleMethod` (deferred to `BIP018-P1` per `BIP027-D7`) are explicitly out of scope.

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

`EffectBodyWalker.java` exhibits the same pattern: dozens of mutable fields on one object mixing immutable callable configuration, control-flow environments (`env`, `activeForIterables`, `loopBreakOrigins`, `activeTryStack`), symbolic HOF flow matrices (`calledCallbacks`, `symParamFlow`/`symThisFlow`/`symExtFlow`), and accumulated summary output flags.

### 2.2 Historical note on `MirLowerer` (retired by `BIP039`)

*Superseded by [`BIP039`](bip039_mir-deorbitation.md):* `MirLowerer.java` and `MirEmitter.java` were originally targeted by `BIP036-P2` and `BIP036-P4`. `BIP039` subsequently deorbited the entire `org.babblelang.ir.mir` / `org.babblelang.opt.mir` / `MirEmitter` tier in favor of unified structured `HIR` (`HirSccpPass` + dominator-scoped `HirAeGraphPass`), eliminating those files altogether.

### 2.3 Why the Wasm backend grew god classes

`BIP025` reached byte-for-byte Argon parity by growing emitters along the JVM backend's lines before `ArchitectureBoundaryTestCase` enforced a repo-wide 2,000-LOC ceiling: `WasmFuncEmitter`, `WasmRuntimeGen`, `WasmCoreEmitter` (984 LOC), and `WasmCallEmitter` (1,220 LOC) have since been split, leaving `WasmObjectSystem` (1,965 LOC) as the remaining `BIP036-P8` target. The backend is HIR-only (it imports `org.babblelang.ir.hir.*`, `LoweringTargets`, `PrimitiveKind`, and `CompilationTarget`, never the parser), so this split is independent of the front-end work and of `BIP015`.

---

## 3. Architectural Decisions (`BIP036-D1`–`BIP036-D6`)

* **`BIP036-D1` — Option A lifetime-separated front-end data model now, `BIP015` Option 2 soon after:** Refactor `TypeChecker` (`BIP036-I1`) and `EffectBodyWalker` (`BIP036-P6`) around explicit lifetime-scoped model objects (`FileFacts`, single-source-of-truth `SlotInference`, fresh-per-walk `TypingPass` + `TypingResults`, `DiagnosticSink`, `EffectFlowState`) without introducing throwaway ANTLR wrapper hierarchies. Every container stays minimal and cleanly keyed so migrating `ParserRuleContext` keys to Babble's owned Java 21 sealed-record AST in [`BIP015`](bip015_ast-in-the-front-end.md) Option 2 is mechanical.
* **`BIP036-D2` — Strict 100% behavioral & IR parity:** `BIP036` changes zero Babble syntax, runtime semantics, diagnostic text/`line:column` coordinates, HIR/`wat` canonical goldens, emitted `.wasm` bytes, or `babble-runtime` classes (`RuntimeBoundaryTestCase`).
* **`BIP036-D3` — Cohesive stage/domain collaborators targeting `<= 1,200` LOC:** Every split extracts package-private collaborators along a single named responsibility (never arbitrary `Part1`/`Part2` slicing) with zero public API churn. Newly extracted or refactored classes target `<= 1,200` LOC to leave headroom for future proposals.
* **`BIP036-D4` — Explicit AST→HIR bridge allowlist *(implemented in `BIP039-I0`)*:** `ArchitectureBoundaryTestCase.HIR_BRIDGE_CLASSES` already allows the explicit HIR bridge classes (`HirBuilder`, `HirDeclLowerer`, `HirCallLowerer`, `HirMatchLowerer`, plus `BabbleCompiler`), keeping every other class in `org.babblelang.ir.*`, `org.babblelang.opt.*`, `org.babblelang.compiler.*`, and `org.babblelang.wasm.*` strictly AST-free and `ScopeAnalysis`-free.
* **`BIP036-D5` — Keep `MirLowerer` purely structural *(retired by `BIP039`)*:** `BIP039` retired `org.babblelang.ir.mir.*` and `org.babblelang.opt.mir.*` and moved dominator-scoped `aegraph` rewriting directly onto structured `HIR` (`HirAeGraphPass`).
* **`BIP036-D6` — Universal repo-wide `<= 1,500`-LOC ceiling:** Upon completing the remaining `BIP036` phases, tighten `ArchitectureBoundaryTestCase.HARD_MAX_LOC` (currently `2,000` with zero `GRANDFATHERED_CEILINGS` exemptions) to `<= 1,500` LOC across `src/main/java/**/*.java` with zero exemptions, add `AxiomData` to `AST_FREE_ANALYSIS_CORES`, and extend `effectCheckerIsolatesReflection` to cover `EffectBodyWalker`.

---

## 4. Implementation Plan (`BIP036-I1`, `BIP036-P5`–`P6`, `BIP036-P8`–`P9` remaining; `BIP036-I3`/`I7` landed; `BIP036-P2`/`P4` retired)

```mermaid
flowchart LR
    P1["BIP036-I1 (Step 1A)\nTypeChecker Data Model"] --> P5["BIP036-P5 (wire TypingResults)\nLoweringAnalyzer"]
    P1 --> P6["BIP036-P6\nEffect layer"]
    P8["BIP036-P8 (WasmObjectSystem)\nWasm backend"]
    P5 --> P9["BIP036-P9\nAxiomData & <=1,500 lock-in"]
    P6 --> P9
    P8 --> P9
```

`BIP036-P2` and `BIP036-P4` were retired by `BIP039`; `BIP036-I3` (`HirBuilder`), `BIP036-I7` (`HirEmitter` and `CallEmitter`), `WasmFuncEmitter`/`WasmRuntimeGen`/`WasmCoreEmitter`/`WasmCallEmitter` (`BIP036-P8` partial), and `ScalarReplacePass` + draining `GRANDFATHERED_CEILINGS` (`BIP036-P9` partial) have already landed. Among the remaining phases, `BIP036-I1` comes first because `BIP036-P5` (wiring `TypingResults`) and `BIP036-P6` consume `TypingResults`; `BIP036-P8` (`WasmObjectSystem`) touches a disjoint package and can run in any order or in parallel. `BIP036-P9` locks in the ceiling last.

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
1. **Single source of truth in [`SlotInference.java`](../../src/main/java/org/babblelang/analysis/SlotInference.java):** Query `inferredType(kind, decl)` and `widening(kind, decl)` directly from `SlotCell` instead of mirroring into `TypeChecker`'s 6 shadow maps (`inferredDefs`/`Members`/`Params`, `def`/`member`/`paramWidenings`), and move `escapingTargets`, `nextEscapingTargets`, `p7Params`, and `failedDefs` into `SlotInference`.
2. **`FileFacts.java` (~110 LOC):** Immutable pre-pass value built once via `FileFacts.collect(pass, file)` owning `occurrenceScopes`, `capturedReassigned`, `exportedTypeNodes`, and `functionReturns` (moving `ReturnFinder` here).
3. **`TypingPass.java` (~160 LOC) + `TypingResults.java` (~180 LOC):** Instantiate a fresh `TypingPass` per walk to **delete `resetPass()` completely**. `TypingPass` owns transient walk state (`types`, `declarationTypes`, `inProgress`, `env`, `loopStack`, `functions`, `functionLiterals`, contextual/recursive inference state); `TypingResults` owns the read-only output tables consumed by `TypedProgram` and `LoweringAnalyzer` (`widened`, `resolvedLiterals`, `callChecks`, `isTargetTypes`, `catchTargetTypes`, `forInfos`, overload maps, and unified SAM targets consolidating `samTargets` / `forElemSamTargets` / `asSamTargets`).
4. **`DiagnosticSink.java` (~150 LOC):** Unifies `diagnostics`, `effectDiagnostics`, `warnings`, `demoteDiagnostics` flush/merge alongside `TypeCheckDiagnostics`.

**Step 1B — Collaborator extraction (package-private in `org.babblelang.analysis`) — *largely landed*:**
`ExpressionTyper.java` (1,380 LOC), `CallableTyper.java` (1,088 LOC), `ExceptionTyper.java` (504 LOC), and `TypeCheckDiagnostics.java` (459 LOC) have already been extracted from `TypeChecker.java` (shrinking it from 3,852 → 1,636 LOC). Completing **Step 1A** above finishes retiring `resetPass()` and trims `TypeChecker.java` below 1,200 LOC.

---

### `BIP036-P2` — `MirLowerer` Decomposition *(Retired by `BIP039`)*

*Retired:* [`BIP039`](bip039_mir-deorbitation.md) deorbited `org.babblelang.ir.mir.*` completely, deleting `MirLowerer` and its collaborators in favor of unified structured `HIR`.

---

### `BIP036-I3` — `HirBuilder` AST→HIR Bridge Decomposition *(Landed in `BIP039-I0`)*

*Landed:* `HirBuilder.java` (1,995 → 1,190 LOC) was decomposed into `HirBuilder`, `HirDeclLowerer`, `HirCallLowerer`, and `HirMatchLowerer`, all registered in `ArchitectureBoundaryTestCase.HIR_BRIDGE_CLASSES` (`BIP036-D4`).

---

### `BIP036-P4` — `MirEmitter` Stage Split *(Retired by `BIP039`)*

*Retired:* [`BIP039`](bip039_mir-deorbitation.md) deleted `MirEmitter`, `MirSlotAllocator`, and `MirAbiBridge`, promoting JVM-category-segregated slot coloring into `HirSlotAllocator` for `HirEmitter`.

---

### `BIP036-P5` — `LoweringAnalyzer` Publisher Split *(Split landed; `TypingResults` wiring follows `BIP036-I1`)*

*Partially landed:* `DispatchTargetDeriver.java` (1,109 LOC) has already been extracted from `LoweringAnalyzer.java` (1,756 → 950 LOC). Once `BIP036-I1` introduces `TypingResults`, switch `LoweringAnalyzer` and `DispatchTargetDeriver` to consume `TypingResults` directly (optionally extracting `HierarchyPublisher` / `RuntimeCheckPublisher` if needed).

---

### `BIP036-P6` — AST Effect-Layer Data-Model Cleanup & Split (`EffectBodyWalker` 2,360 + `CallEffectAnalyzer` 2,138 + `EffectAstExtractors` 1,837 LOC)

> **Implemented via `BIP052` & PR #277:** Items 2 and 3 below (`EffectBodyWalker` and `CallEffectAnalyzer`) were delivered by [`BIP052`](bip052_unified-call-contract-and-effect-checker.md) (`BIP052-I1`–`I6`), which retired `CallEffectAnalyzer`, `JavaCallResultOrigins`, `StoredValueEscapes`, and `BranchValueJoins`, extracted AST-free and reflection-free `EffectFlowState`, `EffectEscapeRules`, `CallContract`, `CallTransfer`, and `CallbackTransfer`, isolated `java.lang.reflect.*` out of `EffectBodyWalker`, and unified all Babble/Java/collection/callback transfers. Item 1 (`EffectAstExtractors` → `EffectAstExtractors` 1,094 LOC algebraic extraction + `ScpAstExtractor` 1,009 LOC SCP termination extraction) landed in PR #277; [`BIP053`](bip053_unified-capabilities-alias-heap-and-typed-tree.md) (`BIP053-I1`) migrates both plus `EffectBodyWalker` (and its helpers) onto AST-free `TypedTree`.

1. **Split [`EffectAstExtractors.java`](../../src/main/java/org/babblelang/analysis/EffectAstExtractors.java) (1,837 LOC → 2 files):**
   - `AlgebraicAstExtractor.java`: pure/mutating expression term extraction into `AlgebraicVerifier`.
   - `ScpAstExtractor.java`: `ParamDesc`, `ScpPathEnv`, `ScpWalker`, and `SizeChangeTermination` graph extraction.
2. **Decompose [`EffectBodyWalker.java`](../../src/main/java/org/babblelang/analysis/EffectBodyWalker.java) (2,360 LOC → ~1,000 LOC):**
   - **`EffectFlowState.java`:** Mutable control-flow state (`env`, `mergeEnvs`, `widenEnvs`, `envsEqual`, `activeForIterables`, `loopBreakOrigins`, `activeTryStack`, `TryFrame`, `ActiveForLoop`), symbolic HOF flow matrices (`calledCallbacks`, `symParamFlow`/`symThisFlow`/`symExtFlow`, `buildSymbolicSummary`), and accumulated summary flags.
   - **`EffectEscapeTracker.java`:** Mutation, storage, escape, and closure-capture checks (`recordTargetMutation`, `markStoredIntoTarget`, `markStoredOrigin`, `markParamEscaped`, `recordReturnOrigin`, `checkClosureCaptureEscape`, `readsMutableBabbleMember`, `isImmutableOuterBinding`), delegating field-reflection queries to `JavaEffectResolver` so `EffectBodyWalker` has zero `java.lang.reflect.*` imports.
   - **`EffectBodyWalker.java`:** Focused strictly on AST statement/expression walking.
3. **Decompose [`CallEffectAnalyzer.java`](../../src/main/java/org/babblelang/analysis/CallEffectAnalyzer.java) (2,138 LOC → ~950 LOC):**
   - **`JavaCallEffectAnalyzer.java`:** Core-collection/array call effects (`evalCoreCollectionCall`, `evalArrayOfCall`, `evalArrayMethodCall`) and Java call / SAM callback effect propagation (`applyJavaCall`, `propagateSamCallbackEffects`, `samInterfaceForJavaType`).
   - **`CallEffectAnalyzer.java`:** Babble callable dispatch, symbolic HOF instantiation, `fn calling f` forwarding, return-origin derivation, and exclusivity checks.

---

### `BIP036-I7` — JVM Backend Emitter Trim *(Landed)*

1. **[`CallEmitter.java`](../../src/main/java/org/babblelang/compiler/CallEmitter.java) *(landed)*:** Extracted `CoreCollectionEmitter.java`, `OverloadAndSpreadEmitter.java`, and `JavaCallEmitter.java`, bringing `CallEmitter.java` from 2,186 → 1,242 LOC.
2. **[`HirEmitter.java`](../../src/main/java/org/babblelang/compiler/HirEmitter.java) *(landed in `BIP039-I0`)*:** Extracted `FrameVarEmitter.java` and `MethodEntryEmitter.java`, bringing `HirEmitter.java` from 1,836 → 1,351 LOC.

---

### `BIP036-P8` — Wasm Backend Split (`WasmObjectSystem` 1,965 LOC remaining; `WasmFuncEmitter`, `WasmRuntimeGen`, `WasmCoreEmitter`, `WasmCallEmitter` splits landed)

All new classes are package-private in `org.babblelang.wasm`, follow the existing `WasmMemberEmitter` / `WasmMatchEmitter` sibling pattern, and stay ASM-free (`wasmBackendFreeOfAsm`) and AST-free. Byte-identical `.wasm` output is checked by `WasmBatestTestCase`'s `wat` goldens and Argon's `scene.ppm`.

*Already landed:*
* [`WasmFuncEmitter.java`](../../src/main/java/org/babblelang/wasm/WasmFuncEmitter.java) (2,360 → 1,341 LOC) via `WasmVarAndDefEmitter.java` and `WasmControlAndTypeEmitter.java`.
* [`WasmRuntimeGen.java`](../../src/main/java/org/babblelang/wasm/WasmRuntimeGen.java) (1,628 → 1,186 LOC) via `WasmNumericRuntimeGen.java`, `WasmValueRuntimeGen.java`, `WasmRuntimeOpsGen.java`, `WasmListOpsGen.java`, `WasmMapSetOpsGen.java`, and `WasmRangeOpsGen.java`.
* [`WasmCoreEmitter.java`](../../src/main/java/org/babblelang/wasm/WasmCoreEmitter.java) (2,463 → 984 LOC) via `WasmLoopEmitter.java` and `WasmCollectionEmitter.java`.
* [`WasmCallEmitter.java`](../../src/main/java/org/babblelang/wasm/WasmCallEmitter.java) (2,323 → 1,220 LOC) via `WasmOverloadEmitter.java` and `WasmTrampolineEmitter.java`.

*Remaining split:*
1. **From [`WasmObjectSystem.java`](../../src/main/java/org/babblelang/wasm/WasmObjectSystem.java) (1,965 LOC → ~900 LOC):** Extract **`WasmDispatchTableGen.java`** for Phase 2 (constructors, generic constructor trampolines, member hooks, itable thunks, `init_objects`), leaving Phase 1 layout declaration, `IfaceInfo`/`ClassInfo`, and interface-bitset `is` / intersection tests.

---

### `BIP036-P9` — `AxiomData` AST Isolation & Repo-Wide Ceiling Lock-In (`ScalarReplacePass` & `GRANDFATHERED_CEILINGS` drain landed)

> **Alignment with `BIP053` and `BIP054` (planned):** [`BIP054`](bip054_java-interop-on-a-sound-core.md) delivers item 1 below (`AxiomParser` / `AxiomData` AST isolation) in **`BIP054-P1`**, and [`BIP053`](bip053_unified-capabilities-alias-heap-and-typed-tree.md) in **`BIP053-I1`** replaced `TypedProgram` and the `TypingResults` class with an AST-free `TypedTree` built after each typing walk, replaces `EffectAstExtractors`, `ScpAstExtractor` (already split out in PR #277), and `EffectBodyWalker`, and migrates all five front-end analyzers (`FieldInitAnalysis`, `EffectCallGraph`, `CoreEffectAnalyzer` + effect helpers, `AlgebraicTermExtractor`, `ScpTerminationExtractor`) and `HirBuilder` onto `TypedTree` — removing ANTLR from `org.babblelang.ir.hir.*` altogether.

1. **Split [`AxiomData.java`](../../src/main/java/org/babblelang/analysis/AxiomData.java) (1,949 LOC):**
   - Extract **`AxiomParser.java`** (ANTLR parsing + canonical-order validation) so **`AxiomData.java`** becomes **100% AST-free** and joins `AST_FREE_ANALYSIS_CORES`.
2. **[`ScalarReplacePass.java`](../../src/main/java/org/babblelang/opt/hir/ScalarReplacePass.java) *(landed in `BIP039-I0`)*:** `RecordLayout.java`, `RecordBetaReducer.java`, and `UnboxedBorrowSpecializer.java` have already been extracted, bringing `ScalarReplacePass.java` from 1,369 → 1,239 LOC.
3. **Harden [`ArchitectureBoundaryTestCase.java`](../../src/test/java/org/babblelang/tests/ArchitectureBoundaryTestCase.java) (`BIP036-D6`):**
   - `GRANDFATHERED_CEILINGS` is already empty (`Map.of()`); tighten `HARD_MAX_LOC` from `2,000` to `<= 1,500` LOC across every `src/main/java/**/*.java` file (splitting any remaining `1,500–2,000`-LOC files first).
   - Add `AxiomData` to `AST_FREE_ANALYSIS_CORES`.
   - Extend `effectCheckerIsolatesReflection` to cover `EffectBodyWalker`.
4. **Docs sync:** Update [`docs/ARCHITECTURE.md`](../ARCHITECTURE.md) collaborator lists and mark remaining `BIP036-P*` phases implemented as they land.

---

## 5. Bridge to `BIP015` Option 2

Executing `BIP036` ahead of [`BIP015`](bip015_ast-in-the-front-end.md) Option 2 (keeping ANTLR4 behind a Babble-owned Java 21 sealed-record AST) directly minimizes the migration blast radius:

```mermaid
flowchart LR
    ANTLR["ANTLR4 Parse Tree\n(Parser + Formatter only)"] -->|"BIP015 Option 2:\n1-pass AstBuilder"| AST["Babble-Owned Sealed AST\n(AstExpr, AstDecl, AstType\nwith dense nodeId / Span)"]
    AST --> FE["Clean Front-End Passes\n(BlockScopes, TypeChecks, Resolver,\nTypeChecker + FileFacts/TypingResults,\nEffectBodyWalker + EffectFlowState,\nLoweringAnalyzer publishers)"]
    FE --> BRIDGE["HIR Bridge\n(HirBuilder, HirDeclLowerer,\nHirCallLowerer, HirMatchLowerer)"]
    BRIDGE --> BACK["100% AST-Free Backends\n(Unified HIR, Opt, JVM compiler, Wasm)\nZero changes for BIP015"]
    AST --> INTERP["Interpreter\n(optional switch from\nBabbleBaseVisitor to AstExpr)"]
```

* **Zero-touch packages/cores in `BIP015` Option 2:** All of `org.babblelang.ir.*` outside the explicit `HIR_BRIDGE_CLASSES` allowlist, all of `org.babblelang.opt.*`, all of `org.babblelang.compiler.*` (outside `BabbleCompiler`), all of `org.babblelang.wasm.*` (32,759 LOC that only consume HIR and `LoweringTargets`), all of `org.babblelang.runtime.*`, and the expanded `AST_FREE_ANALYSIS_CORES` (now including `AxiomData` alongside `TypeAlgebra`, `JavaTypeBridge`, `OverloadSolver`, `Reachability`, `JavaEffectResolver`, `EffectFixpointDriver`, `SymbolicEffectSummary`, `ModalKindTable`, `Purity`, `HostEffects`, `AlgebraicVerifier`, `SizeChangeTermination`, and `MatchExhaustiveness`).
* **Mechanical front-end key swap:** With `TypeChecker`'s scattered state containers consolidated into `FileFacts`, `SlotInference`, and `TypingResults` (and `EffectBodyWalker`'s state into `EffectFlowState`), swapping `ParserRuleContext` keys to owned `AstNode` / dense `nodeId` handles happens in a handful of small, single-responsibility containers instead of inside sprawling monoliths.

---

## 6. Verification & Exit Criteria

**After every remaining phase (`BIP036-I1`, `BIP036-P5`–`P6`, `BIP036-P8`–`P9`):**
1. `mvn test -PO2 -Dtest=ArchitectureBoundaryTestCase,RuntimeBoundaryTestCase`
2. Targeted fast unit suites for the touched subsystem (`TypeCheckerTestCase`, `EffectsTestCase`, `OptimizerTestCase`, `BabbleCompilerTestCase`, `DifferentialTestCase`, `AxiomsTestCase`, and for `BIP036-P8` `WasmCompilerTestCase`, `WasmWriterTestCase`, `WasmBatestTestCase`).
3. `mvn -q test -PO2 -Dtest=BatestTestCase` (4-way behavioral & canonical `HIR` golden parity across `interpret`, `-O0`, `-O1`, `-O2`).

**Milestone exit criteria (before opening PR):**
1. Full `mvn -B package -PO2` green across all 4 JVM modes (`interpret`, `-O0`, `-O1`, `-O2`, with `HirVerifier` and ASM `CheckClassAdapter`) and the Wasm suite (`wasm-js -O1`/`-O2` with Node.js 22+ on `PATH`).
2. Full 4-JVM 6-scope `mvn -q verify -Pbatest` green (`>= 80.0%` line and branch coverage across all 6 scopes, `0` divergences).
3. `ArchitectureBoundaryTestCase` enforces `<= 1,500` LOC across **every** `.java` file in `src/main/java`.
4. `examples/raytracer/raytracer_ppm.ba` renders `examples/raytracer/assets/scene.ppm` byte-for-byte identically on the JVM and through `-target wasm-js`.
5. `-format -check examples src/main/java/org/babblelang/axioms` passes.
