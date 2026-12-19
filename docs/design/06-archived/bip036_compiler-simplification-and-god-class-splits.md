# BIP036: Compiler Simplification, Front-End Data-Model Redesign, and God-Class Splits

> [!NOTE]
> **Archived.** Completed one-off compiler refactoring: the god-class splits, the `TypeChecker` data-model redesign and the empty `GRANDFATHERED_CEILINGS` ratchet all landed, the last split (`AxiomParser`) through `BIP054-I1`. The 2,000-line hard limit is enforced by `ArchitectureBoundaryTestCase`, files above the 1,250-line soft limit are handled by the [`periodic-refactor`](../../../.agents/skills/periodic-refactor/SKILL.md) skill, and [docs/ARCHITECTURE.md](../../ARCHITECTURE.md) describes the current front end and backends.

|                |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |
|----------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**        | 036                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                     |
| **Date**       | 2026-11-25 (closed 2026-12-19)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                          |
| **Status**     | Archived; implemented (`BIP036-D1`–`BIP036-D6` settled; former MIR phases 2 & 4 retired by `BIP039`; `BIP036-I1` (`FileFacts`, `TypingPass`, `DiagnosticSink`, single-source `SlotInference`, `resetPass()` retired), `BIP036-I3` (`HirBuilder` split, later made AST-free by `BIP053-I1`), `BIP036-I5` (`LoweringAnalyzer`/`DispatchTargetDeriver` split & AST-free `TypedTree` wiring via `BIP053-I1`), `BIP036-I6` (effect-layer & extractor splits delivered via `BIP052`, PR #277, and `BIP053-I1`), `BIP036-I7` (`HirEmitter` + `CallEmitter` + `ClassRuntimeHooksGen`), `BIP036-I8` (`WasmFuncEmitter`/`WasmRuntimeGen`/`WasmCoreEmitter`/`WasmCallEmitter`/`WasmObjectSystem` → `WasmITableGen`), and `BIP036-I9` (`ScalarReplacePass`, `AxiomBuiltinParser`, draining `GRANDFATHERED_CEILINGS` to `0` files > 2,000 LOC, and the `AxiomParser`/`AxiomData` AST split delivered by `BIP054-I1`) all landed, with the `41` other files `>= 1,500` LOC absorbed into ongoing `periodic-refactor`)                                                                                                                                                                                                                                                                                                                                 |
| **Depends on** | Type-checker simplification (`RM004`, [bip010_type-checker-simplification.md](bip010_type-checker-simplification.md)), unified structured `HIR` optimizer (`RM010`/`RM013`, [bip014_optimization-passes.md](bip014_optimization-passes.md), [bip039_mir-deorbitation.md](bip039_mir-deorbitation.md)), compiler modularity & structural ceilings (`RM012`, [bip027_tackling-complexity-in-the-compiler.md](bip027_tackling-complexity-in-the-compiler.md)), WebAssembly backend (`RM018`, [bip025_compile-to-wasm.md](../04-implemented/bip025_compile-to-wasm.md)), exception handling ([bip028_exception-handling.md](../04-implemented/bip028_exception-handling.md)), `.batest.md` v2 & IR goldens ([bip029_batest-v2-and-ir-goldens.md](../04-implemented/bip029_batest-v2-and-ir-goldens.md)), immutable `def` / mutable `var` ([bip034_immutable-def-and-mutable-var.md](../04-implemented/bip034_immutable-def-and-mutable-var.md)); complemented by [bip052_unified-call-contract-and-effect-checker.md](../04-implemented/bip052_unified-call-contract-and-effect-checker.md), [bip053_unified-capabilities-alias-heap-and-typed-tree.md](../04-implemented/bip053_unified-capabilities-alias-heap-and-typed-tree.md), and [bip054_java-interop-on-a-sound-core.md](../03-in-progress/bip054_java-interop-on-a-sound-core.md) |
| **Scope**      | Pure internal refactoring and data-model simplification across `org.babblelang.analysis`, `org.babblelang.backend.jvm`, and `org.babblelang.backend.wasm`: fixing the lifetime/state data model in `TypeChecker` (`resetPass()` retirement) and the effect layer, decomposing multi-responsibility classes (`WasmObjectSystem`, `AxiomData`, etc.), enforcing `ArchitectureBoundaryTestCase`'s universal `<= 2,000`-LOC hard ceiling with zero grandfathered exemptions, and tracking remaining `1,500`–`2,000`-LOC files under `periodic-refactor`. Zero surface-syntax, diagnostic, IR, `.wasm`, or `babble-runtime` behavioral changes.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                              |

---

## 1. Summary & Motivation

### 1.1 Why a structural pause is needed (and what already landed)

When `BIP036` was drafted after `RM018` (`master` at `aeeb1a8`, 106,514 LOC in `src/main/java`), `ArchitectureBoundaryTestCase` only capped a manual 3-file list (`CallSolver`, `HirEmitter`, `EffectChecker`), allowing `TypeChecker`, `MirLowerer`, and `WasmFuncEmitter` to exceed 2,000 LOC.

Since then, almost the entire structural program of `BIP036` has landed alongside `BIP031`–`BIP062`:

* **`BIP039` retired the entire MIR stack** (`org.babblelang.ir.mir.*`, `org.babblelang.opt.mir.*`, `MirEmitter`, `MirSlotAllocator`, `MirAbiBridge` — retiring the former MIR phases 2 and 4 completely).
* **`BIP036-I1`, `BIP052`, and `BIP053-I1` completed the front-end & effect-layer redesign:** `TypeChecker.resetPass()` and its 6 shadow maps are retired (`FileFacts`, `TypingPass`, `DiagnosticSink`, single-source `SlotInference`); `BIP052` replaced `CallEffectAnalyzer` and isolated `java.lang.reflect.*` out of effect walking; and `BIP053-I1` deleted `TypedProgram`, `TypingResults`, `EffectBodyWalker`, `EffectAstExtractors`, and `ScpAstExtractor` in favor of AST-free `TypedTree` consumers (`CoreEffectAnalyzer`, `AlgebraicTermExtractor`, `ScpTerminationExtractor`, `LoweringAnalyzer`, `DispatchTargetDeriver`, and `HirBuilder` + its 3 lowerers) — completing `BIP036-I5` and `BIP036-I6` cleanly.
* **`BIP039-I0`, `BIP061-I7`, and periodic refactors cleared all `> 2,000`-LOC monoliths:** `HirBuilder` (`BIP036-I3`), `HirEmitter`, `CallEmitter`, and `ClassGen` → `ClassRuntimeHooksGen` (`BIP036-I7`), `ScalarReplacePass`, `WasmFuncEmitter`, `WasmRuntimeGen`, `WasmCoreEmitter`, `WasmCallEmitter`, `WasmObjectSystem` → `WasmITableGen` (`BIP036-I8`), `AeGraphBuilder` (`ff7139c`), and `TypeChecker` collaborators (`ExpressionTyper`, `ExceptionTyper`, `CallableTyper`, `TypeCheckDiagnostics`) have all been split.
* **[`ArchitectureBoundaryTestCase.java`](../../../babble-tests/src/test/java/org/babblelang/tests/ArchitectureBoundaryTestCase.java) now enforces a universal `HARD_MAX_LOC = 2_000` ceiling with zero exemptions** (`GRANDFATHERED_CEILINGS = Map.of()`) across all production `*.java`/`*.g4`/`*.ba` files under `babble-*/src/main`.

The last targeted structural split of `BIP036` has landed: [`BIP054-I1`](../03-in-progress/bip054_java-interop-on-a-sound-core.md) extracted `AxiomParser` (ANTLR `.ba` axiom walking and canonical-order checks) from `AxiomData` (`BIP036-I9`, `1,829` → `735` LOC), and `AxiomData` joined `AST_FREE_ANALYSIS_CORES`. Because the remaining `41` files in `1,507–1,999` LOC sit below the `2,000`-LOC hard ceiling (with near-ceiling files such as `CoreEffectAnalyzer` `1,999`, `JavaTypeBridge` `1,996`, `TypeAlgebra` `1,993`, `HirSccpBounds` `1,983`, and `BlockScopes` `1,980`), bringing them below `1,250`–`1,500` LOC is handled by `periodic-refactor` sessions rather than a standalone blocking milestone.

### 1.2 Quantitative Baseline (Refreshed 2026-12-15)

Zero files exceed `2,000` LOC (`GRANDFATHERED_CEILINGS` is empty).

#### Remaining `>= 1,500`-LOC Files (`42` files) & Targeted Simplifications

|                                             File                                              |         LOC |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                Notes / Simplification Opportunity                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                |
|-----------------------------------------------------------------------------------------------|------------:|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| [`AxiomData.java`](../../../babble-core/src/main/java/org/babblelang/analysis/AxiomData.java) |     **735** | Down from `1,980` LOC after `AxiomBuiltinParser` extraction (PR #306) and `1,829` LOC before `BIP054-I1` (`BIP036-I9`) moved ANTLR `.ba` axiom parsing & canonical-order checking into `AxiomParser`; the AST-free model & lookup table is in `AST_FREE_ANALYSIS_CORES`.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |
| Other `>= 1,500`-LOC files (`41` files, tracked by `periodic-refactor`)                       | 1,507–1,999 | `CoreEffectAnalyzer` (1,999), `JavaTypeBridge` (1,996), `TypeAlgebra` (1,993), `HirSccpBounds` (1,983), `BlockScopes` (1,980), `CallSolver` (1,979), `EffectChecker` (1,974), `HirSccpPass` (1,967), `TypeAnnotations` (1,962), `Interpreter` (1,952), `AliasHeap` (1,938), `TypeChecker` (1,934), `HirEmitter` (1,930), `WasmMemberEmitter` (1,910), `Type` (1,890), `WasmRuntimeOpsGen` (1,886), `JavaCallLowering` (1,877), `HirDeclLowerer` (1,854), `MatchTyper` (1,838), `HirCanonicalPrinter` (1,828), `WasmRangeOpsGen` (1,795), `WasmProgramLinker` (1,774), `MatchExhaustiveness` (1,768), `WasmArrayOpsGen` (1,758), `BytecodeEffectAnalyzer` (1,748), `InitEffectAnalyzer` (1,739), `ClassGen` (1,737), `BabbleScriptEngine` (1,710), `ExpressionTyper` (1,691), `CallTargetResolver` (1,664), `WasmObjectSystem` (1,652), `CallTransfer` (1,645), `CallEmitter` (1,612), `WasmFuncEmitter` (1,598), `FieldInitAnalysis` (1,596), `DispatchTargetDeriver` (1,586), `WasmStringOpsGen` (1,568), `UnusedDeclarationAnalyzer` (1,542), `HirExpr` (1,523), `TypedTreeEmitter` (1,510), `AssignAndMemberEmitter` (1,507). |

Test files (`TypeCheckerTestCase.java`, `BatestCoverageReporter.java`) and `BytecodeEffectAnalyzer.analyzeSingleMethod` (deferred to `BIP018-P1`/`P2` per `BIP027-D7`) are explicitly out of scope.

---

## 2. Root-Cause Diagnosis

### 2.1 Why `TypeChecker.java` (and `EffectBodyWalker.java`) accumulated complexity: a data-model problem

Merely slicing methods out of `TypeChecker.java` without fixing its underlying state model leaves a thinner façade over the same mutable blackboard. Four concrete data-model flaws explained the friction before `BIP036-I1`, `BIP052`, and `BIP053-I1`:

1. **Struct-of-Arrays keyed by raw ANTLR `ParserRuleContext`:** Because analysis operated directly on generated ANTLR parse-tree nodes (which cannot carry fields or dense IDs), every new language feature (`for`, `is`, overloads, SAM adapters, `try`/`catch`, `match`, `init`) added external `IdentityHashMap<ParserRuleContext, ...>` fields to `TypeChecker` and `.clear()` lines to `resetPass()`. `LoweringAnalyzer` then copied those facts a second time into `ScopeAnalysis` for `HirBuilder`.
2. **Four distinct lifetimes tangled on one mutable object:** `resetPass()` existed because one class mixed:
   - *Immutable whole-file pre-pass facts* (never cleared): `occurrenceScopes`, `capturedReassigned`, `exportedTypeNodes`, `functionReturns`.
   - *Cross-round converged inference state* (persisted across `resetPass()`): `inferredDefs`/`Members`/`Params`, `def`/`member`/`paramWidenings`, `escapingTargets`, `p7Params`.
   - *Per-walk transient scratch & recursion stacks* (wiped every pass): `types`, `declarationTypes`, `inProgress`, `env`, `loopStack`, `inferenceStack`, `inferringResult`, `recursiveFunctions`, `provisionalResults`, `contextual*`, `nextEscapingTargets`, `failedDefs`.
   - *Downstream output facts & separate diagnostic buckets*: `widened`, `callChecks`, `resolvedLiterals`, `forInfos`, `isTargetTypes`, `catchTargetTypes`, SAM maps, overload maps, plus `diagnostics`, `effectDiagnostics`, `warnings`, `demoteDiagnostics`.
3. **Duplicated shadow state across collaborators:** `SlotInference` already owned `SlotCell(value, widenedLine)` for every `def`, member, and parameter, and then copied those values back into **6 shadow maps on `TypeChecker`** (`inferredDefs`, `inferredMembers`, `inferredParams`, `defWidenings`, `memberWidenings`, `paramWidenings`). Similarly, SAM adaptations were split across 3 separate maps (`samTargets`, `forElemSamTargets`, `asSamTargets`).
4. **Star-hub coupling (`new Collaborator(this)`):** Collaborators (`CallSolver`, `SlotInference`, `TypeAnnotations`, `MemberTypes`, `OperatorTypes`, `Narrowing`, `LoweringAnalyzer`, `TypedModuleSummary`, `ExpressionTyper`, `ExceptionTyper`, `CallableTyper`) held `TypeChecker this` as a service locator and mutable blackboard.

`EffectBodyWalker.java` exhibited the same pattern before `BIP052` and `BIP053-I1` replaced it with AST-free `CoreEffectAnalyzer` and `EffectFlowState`.

### 2.2 Historical note on `MirLowerer` (retired by `BIP039`)

*Superseded by [`BIP039`](bip039_mir-deorbitation.md):* `MirLowerer.java` and `MirEmitter.java` were originally targeted by phases 2 and 4 of this BIP. `BIP039` subsequently deorbited the entire `org.babblelang.ir.mir` / `org.babblelang.opt.mir` / `MirEmitter` tier in favor of unified structured `HIR` (`HirSccpPass` + dominator-scoped `HirAeGraphPass`, upgraded to Cranelift-style `AeGraph` in [`BIP057`](../04-implemented/bip057_cranelift-style-acyclic-egraph.md)), eliminating those files altogether.

### 2.3 Why the Wasm backend grew god classes *(addressed in `BIP036-I8`)*

`BIP025` reached byte-for-byte Argon parity by growing emitters along the JVM backend's lines before `ArchitectureBoundaryTestCase` enforced a repo-wide 2,000-LOC ceiling: `WasmFuncEmitter`, `WasmRuntimeGen`, `WasmCoreEmitter`, `WasmCallEmitter`, and `WasmObjectSystem` (`WasmITableGen.java` extracted in `BIP061-I7`, bringing `WasmObjectSystem.java` down to `1,587` LOC) have now all been decomposed (`BIP036-I8`).

---

## 3. Architectural Decisions (`BIP036-D1`–`BIP036-D6`)

* **`BIP036-D1` — Lifetime-separated front-end data model *(implemented via `BIP036-I1`, `BIP052`, `BIP053-I1`)*:** Refactored `TypeChecker` (`BIP036-I1`) around explicit lifetime-scoped model objects (`FileFacts`, single-source-of-truth `SlotInference`, fresh-per-walk `TypingPass`, `DiagnosticSink`); `BIP052` introduced `EffectFlowState` and `BIP053-I1` replaced `TypedProgram`/`TypingResults`/`EffectBodyWalker` with AST-free `TypedTree` (`org.babblelang.analysis.typed`).
* **`BIP036-D2` — Strict 100% behavioral & IR parity:** `BIP036` changes zero Babble syntax, runtime semantics, diagnostic text/`line:column` coordinates, HIR/`wat` canonical goldens, emitted `.wasm` bytes, or `babble-runtime` classes (`RuntimeBoundaryTestCase`).
* **`BIP036-D3` — Cohesive stage/domain collaborators targeting `<= 1,200` LOC:** Every split extracts package-private collaborators along a single named responsibility (never arbitrary `Part1`/`Part2` slicing) with zero public API churn. Newly extracted or refactored classes target `<= 1,200` LOC to leave headroom for future proposals.
* **`BIP036-D4` — Explicit AST→HIR bridge allowlist *(implemented in `BIP039-I0`, tightened by `BIP053-I1`)*:** `BIP053-I1` moved `HirBuilder` and its 3 lowerers onto AST-free `TypedTree`, shrinking `ArchitectureBoundaryTestCase.HIR_BRIDGE_CLASSES` to `BabbleCompiler` alone and keeping every class in `org.babblelang.ir.*`, `org.babblelang.opt.*`, `org.babblelang.backend.*`, `org.babblelang.analysis.model.*`, and `org.babblelang.analysis.typed.*` strictly AST-free.
* **`BIP036-D5` — Keep `MirLowerer` purely structural *(retired by `BIP039`)*:** `BIP039` retired `org.babblelang.ir.mir.*` and `org.babblelang.opt.mir.*` and moved dominator-scoped `aegraph` rewriting directly onto structured `HIR` (`HirAeGraphPass`, rebuilt on `AeGraph` in `BIP057`).
* **`BIP036-D6` — Repo-wide LOC ceiling & AST/reflection invariants *(amended 2026-12-04)*:** `ArchitectureBoundaryTestCase` enforces universal `HARD_MAX_LOC = 2_000` with zero `GRANDFATHERED_CEILINGS` exemptions (`periodic-refactor` handles the remaining `> 1,500`-LOC files incrementally rather than blocking feature milestones), `effectCheckerIsolatesReflection` already covers `CoreEffectAnalyzer`, and `BIP054-I1` adds `AxiomData` to `AST_FREE_ANALYSIS_CORES`.

---

## 4. Implementation Plan (`BIP036-I1`, `BIP036-I3`, `BIP036-I5`–`I9` landed; former MIR phases 2 & 4 retired)

```mermaid
flowchart LR
    I1["BIP036-I1 (Landed)\nTypeChecker Data Model"] --> I5["BIP036-I5 (Landed via BIP053-I1)\nLoweringAnalyzer on TypedTree"]
    I1 --> I6["BIP036-I6 (Landed via BIP052 + BIP053-I1)\nAST-Free Effect Layer"]
    I8["BIP036-I8 (Landed)\nWasm backend splits"]
    I9["BIP036-I9 (Landed via BIP054-I1)\nAxiomParser / AxiomData AST-free"]
```

Former MIR phases 2 and 4 were retired by `BIP039`; `BIP036-I1` (`FileFacts`/`TypingPass`/`DiagnosticSink`), `BIP036-I3` (`HirBuilder`), `BIP036-I5` (`LoweringAnalyzer`/`DispatchTargetDeriver` on `TypedTree`), `BIP036-I6` (`BIP052` + PR #277 + `BIP053-I1`), `BIP036-I7` (`HirEmitter`, `CallEmitter`, and `ClassRuntimeHooksGen`), `BIP036-I8` (`WasmFuncEmitter`/`WasmRuntimeGen`/`WasmCoreEmitter`/`WasmCallEmitter`/`WasmObjectSystem` → `WasmITableGen`), and `ScalarReplacePass` + `AxiomBuiltinParser` + draining `GRANDFATHERED_CEILINGS` and the `AxiomParser`/`AxiomData` split (`BIP036-I9`, delivered by `BIP054-I1`) have all landed.

### `BIP036-I1` — `TypeChecker` Data-Model Redesign & Split *(Landed)*

Delivered **Step 1A** and **Step 1B** inside `org.babblelang.analysis`, retiring `resetPass()` completely (`TypingResults` was subsequently replaced by canonical `TypedTree` in `BIP053-I1`):

```mermaid
flowchart TD
    subgraph Model["Explicit Lifetime Data Models (Landed)"]
        FF["FileFacts (immutable pre-pass)\noccurrenceScopes, capturedReassigned,\nexportedTypeNodes, functionReturns"]
        SI["SlotInference (single source of truth)\nSlotCells, inferred types, widenings,\nescapingTargets, failedDefs"]
        TP["TypingPass (fresh per walk — retired resetPass)\ntypes, declTypes, inProgress, env,\nloopStack, FunctionInferenceState"]
        TT["TypedTree (BIP053-I1 canonical output)\nreplaces TypingResults / TypedProgram"]
        DS["DiagnosticSink\nerrors, effectErrors, warnings, widening notes"]
    end

    subgraph Logic["Cohesive Collaborators (Landed)"]
        TC["TypeChecker\nPass pipeline coordinator"]
        ET["ExpressionTyper\nExpression typing + literals"]
        EX["ExceptionTyper\nBIP028 throw/catch typing & reachability"]
        CT["CallableTyper\nSignatures, SAM flow/demotion, return inference"]
        TD["TypeCheckDiagnostics\nDiagnostic & widening-note formatting"]
    end

    TC --> FF
    TC --> SI
    TC --> TP
    TC --> DS
    TP --> TT
    TC --> ET
    TC --> CT
    TC --> TD
    ET --> EX
    ET --> CT
```

1. **Single source of truth in [`SlotInference.java`](../../../babble-core/src/main/java/org/babblelang/analysis/SlotInference.java):** Queries `inferredType(kind, decl)` and `widening(kind, decl)` directly from `SlotCell` (retiring `TypeChecker`'s 6 shadow maps) and owns `escapingTargets`, `nextEscapingTargets`, `p7Params`, and `failedDefs`.
2. **`FileFacts.java`:** Immutable pre-pass value built once via `FileFacts.collect(pass, file)` owning `occurrenceScopes`, `capturedReassigned`, `exportedTypeNodes`, and `functionReturns`.
3. **`TypingPass.java` + `TypedTreeEmitter.java` (`BIP053-I1`):** Instantiates a fresh `TypingPass` per walk (retiring `resetPass()`) and emits canonical AST-free `TypedTree` directly for all downstream analyzers and `HirBuilder`.
4. **`DiagnosticSink.java`:** Unifies `diagnostics`, `effectDiagnostics`, `warnings`, and `demoteDiagnostics` flush/merge alongside `TypeCheckDiagnostics`.

---

### Former Phase 2 — `MirLowerer` Decomposition *(Retired by `BIP039`)*

*Retired:* [`BIP039`](bip039_mir-deorbitation.md) deorbited `org.babblelang.ir.mir.*` completely, deleting `MirLowerer` and its collaborators in favor of unified structured `HIR`.

---

### `BIP036-I3` — `HirBuilder` AST→HIR Bridge Decomposition *(Landed in `BIP039-I0`, AST-free in `BIP053-I1`)*

*Landed:* `HirBuilder.java` was decomposed into `HirBuilder`, `HirDeclLowerer`, `HirCallLowerer`, and `HirMatchLowerer`, and moved onto AST-free `TypedTree` in `BIP053-I1`.

---

### Former Phase 4 — `MirEmitter` Stage Split *(Retired by `BIP039`)*

*Retired:* [`BIP039`](bip039_mir-deorbitation.md) deleted `MirEmitter`, `MirSlotAllocator`, and `MirAbiBridge`, promoting JVM-category-segregated slot coloring into `HirSlotAllocator` for `HirEmitter`.

---

### `BIP036-I5` — `LoweringAnalyzer` Publisher Split & AST-Free `TypedTree` Wiring *(Landed via `DispatchTargetDeriver` + `BIP053-I1`)*

*Landed:* `DispatchTargetDeriver.java` was extracted from `LoweringAnalyzer.java`, and `BIP053-I1` retired `TypedProgram`/`TypingResults` and switched both `LoweringAnalyzer` and `DispatchTargetDeriver` onto AST-free `TypedTree` (`org.babblelang.analysis.typed`), locking both in `ArchitectureBoundaryTestCase.AST_FREE_ANALYSIS_CORES`.

---

### `BIP036-I6` — Effect-Layer Data-Model Cleanup & Split *(Landed via `BIP052`, PR #277, and `BIP053-I1`)*

> **Delivered & superseded:** `BIP052` (`BIP052-I1`–`I6`) retired `CallEffectAnalyzer`, `JavaCallResultOrigins`, `StoredValueEscapes`, and `BranchValueJoins`, extracted AST-free and reflection-free `EffectFlowState`, `EffectEscapeRules`, `CallContract`, `CallTransfer`, and `CallbackTransfer`, and isolated `java.lang.reflect.*` out of effect walking. PR #277 split `ScpAstExtractor` out of `EffectAstExtractors`, and `BIP053-I1` then deleted `EffectBodyWalker`, `EffectAstExtractors`, and `ScpAstExtractor` completely in favor of AST-free `TypedTree` consumers (`CoreEffectAnalyzer`, `AlgebraicTermExtractor`, `ScpTerminationExtractor`), all locked in `ArchitectureBoundaryTestCase.AST_FREE_ANALYSIS_CORES` and `effectCheckerIsolatesReflection`.

---

### `BIP036-I7` — JVM Backend Emitter Trim *(Landed)*

1. **[`CallEmitter.java`](../../../babble-backend-jvm/src/main/java/org/babblelang/backend/jvm/CallEmitter.java) *(landed)*:** Extracted `CoreCollectionEmitter.java`, `OverloadAndSpreadEmitter.java`, and `JavaCallEmitter.java`, bringing `CallEmitter.java` from 2,186 → 1,242 LOC.
2. **[`HirEmitter.java`](../../../babble-backend-jvm/src/main/java/org/babblelang/backend/jvm/HirEmitter.java) *(landed in `BIP039-I0`)*:** Extracted `FrameVarEmitter.java` and `MethodEntryEmitter.java`, bringing `HirEmitter.java` from 1,836 → 1,351 LOC.
3. **[`ClassGen.java`](../../../babble-backend-jvm/src/main/java/org/babblelang/backend/jvm/ClassGen.java) *(landed in `BIP061-I7`)*:** Extracted `ClassRuntimeHooksGen.java` (462 LOC), bringing `ClassGen.java` down to 1,591 LOC.

---

### `BIP036-I8` — Wasm Backend Split *(Landed)*

All extracted classes are package-private in `org.babblelang.backend.wasm` (or `org.babblelang.runtime.wasm`), stay ASM-free (`wasmBackendFreeOfAsm`) and AST-free, and preserve byte-identical `.wasm`/`wat` output:

* `WasmFuncEmitter.java` via `WasmVarAndDefEmitter.java` and `WasmControlAndTypeEmitter.java`.
* `WasmRuntimeGen.java` via `WasmNumericRuntimeGen.java`, `WasmValueRuntimeGen.java`, `WasmRuntimeOpsGen.java`, `WasmListOpsGen.java`, `WasmMapSetOpsGen.java`, and `WasmRangeOpsGen.java`.
* `WasmCoreEmitter.java` via `WasmLoopEmitter.java` and `WasmCollectionEmitter.java`.
* `WasmCallEmitter.java` via `WasmOverloadEmitter.java` and `WasmTrampolineEmitter.java`.
* [`WasmObjectSystem.java`](../../../babble-backend-wasm/src/main/java/org/babblelang/backend/wasm/WasmObjectSystem.java) via [`WasmITableGen.java`](../../../babble-backend-wasm/src/main/java/org/babblelang/backend/wasm/WasmITableGen.java) (`654` LOC, landed in [`BIP061-I7`](../04-implemented/bip061_profile-guided-sroa-inlining-and-jvm-codegen.md)), bringing `WasmObjectSystem.java` from `2,000` → `1,587` LOC while adding `$u0` unboxed-record itable bridges.

---

### `BIP036-I9` — `AxiomData` AST Isolation & Ceiling Policy *(Landed; `AxiomParser` delivered by `BIP054-I1`)*

1. **Split [`AxiomData.java`](../../../babble-core/src/main/java/org/babblelang/analysis/AxiomData.java) (1,829 → 735 LOC, delivered by [`BIP054-I1`](../03-in-progress/bip054_java-interop-on-a-sound-core.md)):**
   - Extracted **`AxiomParser.java`** (ANTLR `.ba` parsing + canonical-order validation, 1,120 LOC) so **`AxiomData.java`** is **100% AST-free** and in `AST_FREE_ANALYSIS_CORES`.
2. **[`ScalarReplacePass.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/ScalarReplacePass.java) *(landed in `BIP039-I0` & `BIP061-I7`)*:** `RecordLayout.java`, `RecordBetaReducer.java`, `UnboxedBorrowSpecializer.java`, and `InterfaceUnboxSpecializer.java` have all been extracted.
3. **Ceiling policy (`BIP036-D6`, amended 2026-12-04):**
   - `ArchitectureBoundaryTestCase.GRANDFATHERED_CEILINGS` is already empty (`Map.of()`) under universal `HARD_MAX_LOC = 2_000`, and `effectCheckerIsolatesReflection` already covers `CoreEffectAnalyzer`.
   - `BIP054-I1` added `AxiomData` to `AST_FREE_ANALYSIS_CORES`.
   - The remaining `41` files sitting at or above `1,500` LOC are absorbed into ongoing `periodic-refactor` sessions rather than holding back a blocking milestone.

---

## 5. Historical Bridge to `BIP015`

*Note (2026-12-06):* [`BIP053-I1`–`I2`](../04-implemented/bip053_unified-capabilities-alias-heap-and-typed-tree.md) already confined the ANTLR4 parse tree to the front end (`TypedTree` sits between `TypeChecker` and all five analyzers plus `HirBuilder`, `org.babblelang.analysis.model` is 100% AST-free, and `BIP054-I1` isolates `AxiomData`). That completes `BIP015` §1.1's layering directly and removes the motivation for `BIP015` Option 2.

---

## 6. Verification & Exit Criteria

**For the last phase (`BIP036-I9` via `BIP054-I1`):**
1. `mvn test -pl babble-tests -PO2 -Dtest=ArchitectureBoundaryTestCase,RuntimeBoundaryTestCase`
2. Targeted fast unit suites for the touched subsystem (`AxiomsTestCase` for `BIP054-I1`).
3. `mvn -q test -pl babble-tests -PO2 -Dtest=BatestTestCase` (4-way behavioral & canonical `HIR` golden parity across `interpret`, `-O0`, `-O1`, `-O2`).

**Milestone exit criteria (`BIP036` closed by `BIP054-I1`):**
1. Full `mvn -B package -PO2` green across all 4 JVM modes (`interpret`, `-O0`, `-O1`, `-O2`, with `HirVerifier` and ASM `CheckClassAdapter`) and the Wasm suite (`wasm-js -O0`/`-O1`/`-O2` with Node.js 24+ on `PATH`).
2. Full 4-JVM 7-scope `mvn -q verify -Pbatest` green (`>= 80.0%` line and branch coverage across all 7 scopes, `0` divergences).
3. `ArchitectureBoundaryTestCase` enforces universal `<= 2,000` LOC with zero `GRANDFATHERED_CEILINGS` and `AxiomData` in `AST_FREE_ANALYSIS_CORES`.
4. `examples/raytracer/raytracer_ppm.ba` renders `examples/raytracer/assets/scene.ppm` byte-for-byte identically on the JVM and through `-target wasm-js`.
5. `-format -check examples babble-core/src/main/java/org/babblelang/axioms babble-core/src/main/resources/org/babblelang/std` passes.
