# Babble Refactoring Invariants & Verification Reference

Read this reference before designing architectural options in Phase 2 or executing edits in Phase 4.

## 1. Architecture Boundaries (`ArchitectureBoundaryTestCase`)

`babble-tests/src/test/java/org/babblelang/tests/ArchitectureBoundaryTestCase.java` enforces bytecode-level architectural boundaries across all 9 production reactor modules (`babble-runtime`, `babble-core`, `babble-backend-jvm`, `babble-backend-wasm`, `babble-lsp`, `babble-cli`, `babble-crib`, `babble-maven-plugin`, plus `babble-tests` for test bytecode checks):

- **Zero split packages (`noSplitPackagesAcrossProductionModules`)**: No Java package may span more than one production Maven module.
- **No reverse dependencies into interpreter (`noReverseDependencyIntoInterpreterOrEngineImpl`)**: `analysis`, `ir`, `opt`, `compiler`, `backend.jvm`, `backend.wasm`, and `runtime.wasm` must never reference `org.babblelang.engine.impl.*`.
- **AST isolation (`astIsolatedFromIrOptCompilerAndAnalysisCores`)**: Zero `org.antlr.*` or `org.babblelang.parser.*` references in:
  - `org.babblelang.ir.*` (100% AST-free since `BIP053-I1`: `HirBuilder` and its collaborators consume `TypedProgramTree`),
  - `org.babblelang.opt.*`,
  - `org.babblelang.compiler.*` (except `HIR_BRIDGE_CLASSES`, currently only `org.babblelang.compiler.BabbleCompiler`),
  - `org.babblelang.backend.jvm.*`,
  - `org.babblelang.backend.wasm.*` and `org.babblelang.runtime.wasm.*`,
  - `org.babblelang.analysis.typed.*`, `org.babblelang.analysis.model.*`, and every class listed in `AST_FREE_ANALYSIS_CORES`.
  - *Implication for refactoring analysis cores*: New classes extracted from or replacing AST-free analysis cores should stay AST-free and be registered in `AST_FREE_ANALYSIS_CORES` (or placed in `analysis.model` / `analysis.typed` when appropriate).
- **Transitive `TypedTree` & model isolation (`typedTreeAndModelAreTransitivelyAstIsolated`)**: `org.babblelang.analysis.typed.*` and `org.babblelang.analysis.model.*` must be transitively isolated from AST (`org.antlr.*`, `org.babblelang.parser.*`), `org.babblelang.engine.*`, and front-end `org.babblelang.analysis.*` classes outside `analysis.typed` and `analysis.model`.
- **`ScopeAnalysis` isolation (`scopeAnalysisIsolatedFromIrOptAndCompiler`)**: Zero `ScopeAnalysis` references in `ir`, `opt`, `compiler` (except `BabbleCompiler`), `backend.jvm`, `backend.wasm`, or `runtime.wasm`.
- **`EffectChecker` reflection isolation (`effectCheckerIsolatesReflection`)**: `EffectChecker`, `CoreEffectAnalyzer`, `AssignEffectAnalyzer`, `CallableSummary`, `JavaCallProfile`, `MemberReadEffectAnalyzer`, `BorrowLiveness`, `EffectFlowState`, `EffectEscapeRules`, `EffectDiagnosticPort`, `CallContract`, `CallTransfer`, `CallbackTransfer`, and `CallTargetResolver` must never reference `java.lang.reflect.*` directly (keep reflection isolated in `JavaCallLowering` / `JavaEffectResolver` / `BytecodeEffectAnalyzer`).
- **Zero-ASM & backend/core isolation**:
  - Zero `org.objectweb.asm.*` references anywhere in Babble production or test bytecode across all reactor modules (`noAsmReferencesInProductionOrTestBytecode`; JDK 25 `java.lang.classfile` is used everywhere).
  - `org.babblelang.engine.*` and `org.babblelang.compiler.*` must never reference `backend.jvm`, `backend.wasm`, `runtime.wasm`, or `babblebabble` (`coreEngineAndCompilerFreeOfBackendsAndBabbleBabble`; backends wire via `ServiceLoader` SPIs).
  - `babble-backend-jvm` and `babble-backend-wasm` are isolated at compile time by Maven's reactor DAG.
- **`@TestOnly` hygiene (`testOnlyMembersCalledFromTestsOnly`)**: Members annotated `@TestOnly` (`org.babblelang.common.TestOnly`) may never be called from production code outside another `@TestOnly` member. Prefer moving pure test helpers to a same-package class under `babble-tests/src/test/java` (or the owning module's `src/test/java`).
- **Hard 2,000-LOC ceiling (`productionSourcesRespectHardSizeCeiling`)**: Every `*.java` and `*.ba` file under `<module>/src/main` must be `<= 2,000` physical LOC (`GRANDFATHERED_CEILINGS` is currently empty). If a legacy ceiling ever exists, tighten it (slack `> 50` fails) or remove it once `<= 2,000`.
- **Adjacent-layer sharing vs. forbidden leaks**: The rules above forbid *reverse* or *leaky* dependencies (parse trees past `TypedTree`, `ScopeAnalysis` in HIR/backends, JVM types in Wasm, compiler types in runtime, etc.), not intentional redesign or sharing across adjacent pipeline interfaces. When redesigning a layer (e.g., `TypedTree` → `HirBuilder` → `opt/hir` → backends), inspect the layers immediately above and below — unifying representations or sharing clean data structures over explicit layer interfaces is encouraged when it eliminates redundant copying, side-table threading, or translation boilerplate.

## 2. Runtime & AOT Boundary (`RuntimeBoundaryTestCase`)

- `babble-runtime` (`org.babblelang.runtime.jvm.*`, `org.babblelang.runtime.tensor.*`, and `org.babblelang.common.*`) is a `java.base`-only JPMS module packaged into standalone `babblec` AOT jars (`-target jvm`) and must remain free of compiler, analysis, ANTLR, ASM, backend, and interpreter dependencies.
- Run `./src/tools/ci_gate.sh --skip-build --mode O1 --test ArchitectureBoundaryTestCase,RuntimeBoundaryTestCase` after any cross-package move or class extraction.

## 3. Axioms Rule (`AxiomsTestCase`)

- Built-in assumptions about Java classes/methods/constructors, nullability annotations, optimizer `foldable`/`idempotent` methods, and Babble built-ins belong strictly in `babble-core/src/main/java/org/babblelang/axioms/` — never hardcoded in `analysis`, `opt`, or `compiler` (`AxiomsTestCase` enforces `BuiltinAxioms.EMPTY`).

## 4. Performance-Sensitive Hot Paths

Treat these subsystems as performance-sensitive when simplifying or redesigning:

- **Interpreter**: `org.babblelang.engine.impl.Interpreter`
- **IR lowering & codegen**: `HirBuilder`, `HirEmitter`, `WasmFuncEmitter`, `WasmMemberEmitter`, `WasmRuntimeOpsGen`
- **Runtime dispatch, collections & tensors**: `org.babblelang.runtime.jvm.*`, `org.babblelang.runtime.tensor.*`, and `org.babblelang.common.*`

Avoid introducing unnecessary boxing, extra per-node/per-call allocations, deep virtual/megamorphic dispatch layers, or redundant map lookups inside hot loops. When restructuring compiler/IR/runtime hot paths:

- Verify `examples/raytracer/assets/scene.ppm` still renders byte-for-byte identically.
- Spot-check `org.babblelang.bench.Benchmarks` if hot-loop structure changed significantly.

## 5. Tiered Verification Ladder (CPU-Aware)

### Fast inner loop (after each incremental step)

1. Build once (`mvn -q install -DskipTests -Dspotless.check.skip=true`) and recycle `-crib` if running (`POST /recycle`, checking `GET /health`'s `"root"` matches `pwd` when concurrent worktrees are active).
2. Run targeted `.batest.md` neighbor specs across all modes (`interpret`, `-O0`, `-O1`, `-O2`, `wasm-O1`, `wasm-O2`) via `-crib` (`POST /crib?modes=all&fresh=true&strict=true`) — or filtered `BatestTestCase` (`-Dbatest.filter=<dir>/<file>.batest.md`, comma-separated, never `|`).
3. Run single-leg boundary and unit checks (avoids tripling wall time across Surefire's 3 legs):

   ```bash
   ./src/tools/ci_gate.sh --skip-build --mode O1 --test ArchitectureBoundaryTestCase,RuntimeBoundaryTestCase,<AffectedTestCase>
   ```
4. Confirm oracle protection:

   ```bash
   git status -- babble-tests/src/test/batest
   ```

   On Track B/C this must be completely empty. On Track A (when executing a signed-off refactoring BIP), any diff must be strictly limited to explicitly authorized `hir`/`wat` blocks under `babble-tests/src/test/batest/compiler/` with zero changes to `stdout`/`error` assertions.

### Milestone / PR gate (end of session)

- **Multi-core workstations (`>= 8` CPUs)**: use `./src/tools/ci_gate.sh --protect-batest` for broad inner-loop checks, then **before opening the PR**: (1) commit and push `origin/<branch>`, (2) run the JaCoCo coverage gate (`./src/tools/ci_gate.sh --coverage --protect-batest` inside `babble-ci:jdk25-node24`, or `./src/tools/ci_gate.sh --protect-batest` + `mvn -q verify -Pbatest`, plus `--argon` / `--dogfood` if touched), (3) close any coverage drop (with Java-value unit tests under `src/test/java` when `.batest.md` is frozen on Track B/C, or `-crib` probes via [`batest-coverage`](../../batest-coverage/SKILL.md) + `./src/tools/ci_gate.sh --coverage-scope <scope> --inspect <Classes>` when `.batest.md` is not frozen) and commit and push `origin/<branch>`, (4) rebase/squash onto fresh `origin/master`, push, and **only then** open the PR:

  ```bash
  ./src/tools/ci_gate.sh --coverage --protect-batest
  ```
- **Low-CPU hosts (`<= 2` CPUs, e.g., cloud devboxes)**: do **not** run broad local `./src/tools/ci_gate.sh` sweeps, full multi-mode `batest`, or standalone dogfood builds locally (they routinely hit 10-minute timeouts). Verify locally with `-crib` neighbor specs, single-leg unit/boundary tests, Spotless, `-format -check`, `audit_file_sizes.py --check-hard-limit`, and `scene.ppm`, then **before opening the PR**: (1) commit and push `origin/<branch>`, (2) run `./src/tools/ci_gate.sh --coverage --protect-batest` (auto-dispatching `maven.yml` on `origin/<branch>`), (3) close any coverage drop locally (Java-value unit tests under `src/test/java` on Track B/C when `.batest.md` is frozen, or `-crib` probes when `.batest.md` is not frozen) and commit and push `origin/<branch>`, (4) rebase/squash onto fresh `origin/master`, push, and **only then** open the PR and watch GitHub Actions (`gh pr checks <N> --watch --fail-fast`).
- **Checklist commands**:

  ```bash
  # Hard-limit & net-LOC audit
  python3 .agents/skills/periodic-refactor/scripts/audit_file_sizes.py --check-hard-limit

  # Spotless (Java, C11, Markdown)
  mvn -q spotless:apply && mvn -q spotless:check

  # Formatter cleanliness on repository .ba files
  java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar -format -check \
      examples \
      babble-core/src/main/java/org/babblelang/axioms \
      babble-core/src/main/resources/org/babblelang/std \
      babble-lsp/src/main/babble

  # BIP link/folder integrity (mandatory for Track A BIP deliverables)
  python3 src/tools/bip.py check
  ```
