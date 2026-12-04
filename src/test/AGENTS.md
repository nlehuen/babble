# Testing guidelines (`src/test/`)

This file is the authoritative guide for authoring, organizing, and verifying tests across Babble's test suite (`BIP009`, `BIP029`, `BIP037`). For `.batest.md` file syntax, size budgets, IR golden directives, and the manual review checklist, see [`batest/AGENTS.md`](batest/AGENTS.md).

## Default to `.batest.md` (Spec-Driven Development)

**Write `.batest.md` specification cases under `src/test/batest/<topic>/` by default** for every new language feature, bug fix, type/effect rule, module/session interaction, Java interop behavior, runtime edge case, compiler lowering, or optimizer transformation.

A single `.batest.md` case automatically verifies:

1. **All 4 JVM execution modes** (`interpret`, `compile -O0`, `compile -O1`, and `compile -O2` under `-PO2`/`-Pbatest`) with `HirVerifier` and ASM `CheckClassAdapter`.
2. **WebAssembly 3.0 parity** (`WasmBatestTestCase`, `wasm-js -O1` and `-O2`) for every portable case, plus optional `wat` golden checks (`BIP025-I5`, `BIP039`).
3. **Canonical compiler IR invariants** (`hir -O0`, `hir -O1`, `hir -O2` `before`/`final`/`after:<Pass>`) verifying inferred types, effects, algebraic properties, optimizations, and lowering (`BIP029`, `BIP039`).
4. **Grammar & formatter hygiene** — pure `PredictionMode.SLL` parsing (`ParserGrammarTestCase`) and idempotent formatting (`FormatterTestCase`).
5. **7-scope JaCoCo coverage gating** (`>= 80%` line and `>= 80%` branch from `.batest.md` alone across interpreter, `-O0`, `-O1`, `-O2`, shared front end, shared runtime, and stdlib via `mvn -q verify -Pbatest`, and `>= 90%` combined with the Java unit tests).

## Where coverage comes from: `.batest.md` first, Java unit tests for what Babble cannot express

**Most coverage comes from `.batest.md`.** The `-Pbatest` JaCoCo gate measures each scope three ways: from the `.batest.md` shards (`BatestTestCase` in each mode) alone, from the Java unit tests alone (one `unit-coverage` shard: every `src/test/java` test except the `.batest.md` runners, run once in compile `-O1`), and from both combined. Each scope needs `>= 80%` line and branch coverage from `.batest.md` alone, so every behavior a Babble program can show is specified there, and `>= 90%` combined, which the unit tests below close. [`coverage-gate.properties`](coverage-gate.properties) sets a scope's own target instead of 90%: `98%` lines and branches for the Interpreter, the slow reference every compiled mode is tested against, reached mostly through `.batest.md` and completed by Java tests of what Babble cannot drive (its standalone constructor, thread interrupts). Combined branch coverage is ratcheted toward the target: a scope still below it is held at a branch floor that only goes up. After adding tests, raise the floors with `mvn -q verify -Pbatest -Dbatest.updateCoverageFloors=true` (measured coverage minus a 0.25-point noise allowance, rounded down to 0.5%; a floor leaves the file once its scope reaches its target) and commit the file; never lower a floor. The ranked hotspots and `target/batest-report/uncovered.txt` list what `.batest.md` leaves uncovered; the *COVERAGE BY SOURCE* table and `summary.json` (`scopes`, `unitScopes`, `combinedScopes`) show all three.

**A test that starts from Babble source code belongs in `.batest.md`.** If the input of a test is a Babble program, write it as a `.batest.md` case, even when what it checks is IR (`hir` goldens), Wasm (`wat` goldens), a diagnostic, or an effect, so long Babble strings should almost never appear in Java tests. The only exceptions are the rows of the table below whose assertion `.batest.md` cannot express (bytecode/reflection inspection, exact `line:column` tables, formatter layout, CLI/AOT/REPL/filesystem harnesses); keep their Babble snippets to a few lines, and when a missing `.batest.md` directive is the obstacle, prefer extending the `.batest.md` harness (`org.babblelang.tests.batest`) over writing Babble in Java.

**Exhaustive low-level coverage comes from Java unit tests that start from Java values.** Babble's surface syntax only reaches a subset of the combinations that the type, effect, and optimizer cores handle (types, effect sets, axioms, bounds, or HIR shapes that no program can produce today, or only through long chains of unrelated features), so very high branch coverage of those cores is often impossible from `.batest.md` alone. Close that gap with direct unit tests of the core's Java API, built from Java values (`Type`, `EffectSet`, `IntBounds`, `AxiomData.MemberAxiom`, hand-built `HirExpr`/`HirModule`, fixture Java classes) rather than from Babble source:

- **Good candidates** are self-contained algebras and analyses with no AST dependency: `TypeAlgebra`, `MatchExhaustiveness`, `OverloadSolver`, `HirConstFolder`, `HirSccpBounds`, `AxiomData`, `IntBounds`, `EGraph`. Prefer **laws over examples**: reflexivity/transitivity of relations, commutativity and upper-bound properties of joins, partitions (`narrowTarget` / `subtractType`), round trips (parse/print), fixpoint convergence, and agreement with the JVM's own semantics (folding vs Java arithmetic), checked over small generated sets of values.
- **Poor candidates** are the code generators (`Wasm*Gen`, `Wasm*Emitter`, `ClassGen`, `CallEmitter`, `HirEmitter`) and whole-program passes whose contract is a program transformation (`HirSccpPass`, `InlinePass`): their output is code, so `.batest.md` parity runs with `HirVerifier`/`CheckClassAdapter` and `hir`/`wat` goldens test them better than Java goldens that churn with every codegen change.
- Put such a test in the core's own package under `src/test/java/` (package-private access, e.g. `org.babblelang.analysis`, `org.babblelang.opt.hir`), named after the class or subsystem it tests (`TypeAlgebraTestCase`).

## When to write a Java JUnit test instead

Besides the low-level unit tests above, add or extend JUnit tests under `src/test/java/` **only for invariants that `.batest.md` cannot observe directly**:

|                                       Category                                        |                                                                                                                                                              Why Java JUnit is required                                                                                                                                                              |                                                                 Where it lives                                                                 |
|---------------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------|
| **JVM bytecode, reflection & classloader internals**                                  | ASM opcode inspection (`INVOKEINTERFACE`, `INSTANCEOF`, `CHECKCAST`, zero `invokedynamic`, SROA/FBIP/GVN bytecode checks), `Class.getSuperclass()` / `Proxy.isProxyClass`, package-private `CompositeClassLoader` / `ScriptClassWriter`, synthetic child-`ClassLoader` isolation, stack-trace line numbers, method/constant chunking                 | `org.babblelang.compiler.*`, `BabbleCompilerTestCase`, `OptimizerTestCase`                                                                     |
| **Exact `line:column` & multi-diagnostic goldens**                                    | `.batest.md` normalizes line coordinates and stops on the first fatal error; exact coordinate tables and multi-error recovery need Java goldens                                                                                                                                                                                                      | `TypeCheckerTestCase`, `ResolverTestCase`                                                                                                      |
| **Formatter exact layout & CLI**                                                      | Exact whitespace/newline layout goldens and `-format` CLI flags (`-w`, `-l`, `-check`)                                                                                                                                                                                                                                                               | `FormatterTestCase`, `BabblefmtTestCase`                                                                                                       |
| **CLI, AOT (`babblec`), REPL terminal, filesystem modules & examples**                | Spawning fresh JREs/jars, real paths/symlinks, JLine terminal completion/transcripts, `ModuleSource` call recording, compiling `examples/`                                                                                                                                                                                                           | `MainTestCase`, `BabblecTestCase`, `ReplTestCase`, `TerminalInputTestCase`, `FileModulesTestCase`, `ModuleSourcesTestCase`, `ExamplesTestCase` |
| **Internal data structures, axioms, printers, Wasm writer & architecture boundaries** | Direct Java API unit tests (`EGraph`, `TypeAlgebra`, `EffectCore`, `ModalKinds`, `JavaTypeBridge`, `RangeRuntimeTestCase`, `HirCanonicalPrinter`, `BytecodeEffectAnalyzer`, `AxiomsTestCase`, `AxiomCheckerTestCase`, `WasmWriterTestCase`, `InterpreterNamespaceTest`, `ArchitectureBoundaryTestCase`, `RuntimeBoundaryTestCase`, `tests/batest/*`) | `org.babblelang.analysis.*`, `org.babblelang.tests.*`, `org.babblelang.tests.batest.*`                                                         |

When writing an ASM/reflection or Java-API test, **keep it strictly focused on the JVM/API assertion** — do not duplicate 3-mode behavioral parity loops or runtime error matrices that belong in `.batest.md`.

## Legacy suites & anti-patterns

- **Never recreate `src/test/babble/`** or add standalone `.ba` test scripts; end-to-end language tests live in `src/test/batest/` (`BIP037-D2`).
- **Do not embed Babble programs in Java tests** to check behavior, IR, Wasm, diagnostics, or effects: that is a `.batest.md` case (see above). Existing inline-Babble suites are legacy; migrate cases out of them rather than adding to them.
- **Do not add new behavioral/feature tests to legacy JUnit suites** (`DifferentialTestCase` inline snippets, legacy `Babble*TestCase` behavioral classes such as `BabbleExpressionsTestCase` / `BabbleFunctionsTestCase` / `BabbleObjectModelTestCase`, or old phase-named `Bip###P#*` / `Rm###P#*` classes). Put new behavioral and IR-verifiable tests in `src/test/batest/`.
- **Name files and classes after features or subsystems**, never after implementation phases (`Bip020P1*`, `Rm003P2*`), grab-bag buckets (`*_edges`), or numbered chunks (`*_1`, `*_2`). Never mention unimplemented `RM###` identifiers in test code, comments, filenames, or prose.

## Test suite layout

|                     Path                     |                                                                                                                                                          Contents                                                                                                                                                          |
|----------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `src/test/batest/`                           | Primary specification corpus (`syntax/`, `primitives/`, `control/`, `functions/`, `objects/`, `types/`, `effects/`, `modules/`, `sessions/`, `java/`, `compiler/`, `caches/`, `runtime/`). See [`batest/AGENTS.md`](batest/AGENTS.md).                                                                                     |
| `src/test/java/org/babblelang/compiler/`     | Package-private compiler internals & JVM bytecode/reflection invariants (`CompilerClassLoaderAndLcaTestCase`, `JvmClassAndInterfaceBytecodeTestCase`).                                                                                                                                                                     |
| `src/test/java/org/babblelang/analysis/`     | Direct unit tests of isolated front-end analysis cores (`TypeAlgebra`, `EffectCore`, `ModalKinds`, `JavaTypeBridge`, `AxiomData`, `AlgebraicAndTermination`, `Rm003P1AnalysisTestCase`).                                                                                                                                   |
| `src/test/java/org/babblelang/opt/hir/`      | Package-private optimizer internals (`HirSccpBoundsTestCase`: the CVRP lattice, flow join/widening, and condition refinement on hand-built HIR).                                                                                                                                                                           |
| `src/test/java/org/babblelang/wasm/`         | Linker tests on hand-built `HirModule`s for what `.batest.md` cannot reach (`WasmProgramLinkerTestCase`: `wasm-bare` vs `wasm-js` entry-point exports, deduplicated `axiom wasm.*` host imports and their signatures, empty programs); linking of real programs is specified in `batest/compiler/wasm_lowering.batest.md`. |
| `src/test/java/org/babblelang/tests/batest/` | `.batest.md` parser, runner, IR assertion checker, updater, Wasm parity runner (`WasmBatestTestCase`), coverage reporter (`BatestCoverageReporter`), and harness tests.                                                                                                                                                    |
| `src/test/java/org/babblelang/tests/`        | Focused Java-API, CLI/AOT/REPL, formatter, parser-SLL, boundary, axiom, printer, and legacy suites, plus test fixtures (`JavaClassDemo`, `NodeWasmRunner`, `BabbleTestBase`).                                                                                                                                              |
| `src/test/java/org/babblelang/repl/`         | Terminal line-editing & completion tests (`TerminalInputTestCase`).                                                                                                                                                                                                                                                        |
| `src/test/java/org/babblelang/bench/`        | Microbenchmarks (`Benchmarks`, not a JUnit test).                                                                                                                                                                                                                                                                          |
| `src/test/coverage-gate.properties`          | Per-scope settings of the combined (`.batest.md` + unit tests) gate: a scope's own target (`combined.target.interpreter=98.0`) and the ratcheted branch floors of the scopes still below their target (raise with `-Dbatest.updateCoverageFloors=true`, never lower).                                                      |
| `src/test/resources/`                        | JUnit Jupiter concurrency config (`junit-platform.properties`) and test fixtures.                                                                                                                                                                                                                                          |

## Concurrency, isolation & determinism

- **Parallel JUnit execution**: `src/test/resources/junit-platform.properties` runs test classes and methods concurrently inside each Surefire fork (`dynamic`, `factor = 1.0`). Any JUnit test that mutates process-global `System` properties or `System.out`/`System.err` **must** carry `@ResourceLock(Resources.GLOBAL)`.
- **Determinism**: never depend on default `ClassName@<identityHash>`, wall-clock timestamps, unordered `HashMap`/`HashSet` iteration order, host paths, or multi-threaded interpreter runs (the interpreter is single-threaded).
- **Cross-JDK parity**: CI runs JDK 21 (`release 21`). Avoid depending on JDK-version-specific reflective messages outside normalized patterns.
- **No concurrent Maven runs on one workspace**: never run two `mvn` commands simultaneously against the same `target/` directory.

## Fast inner loop vs full verification

Prefer **narrow tests first** while iterating; run the full multi-JVM Maven passes only at milestones or before finishing a task:

```bash
# Fast filtered .batest.md loop across interpret, -O0, -O1 (add -PO2 for -O2, add WasmBatestTestCase for Wasm)
mvn -q -pl babble-tests test -Dtest=BatestTestCase -Dbatest.filter=types/arrays.batest.md
mvn -q -pl babble-tests test -PO2 -Dtest=BatestTestCase,WasmBatestTestCase -Dbatest.filter=compiler/jvm_interfaces.batest.md

# Bless stale exact-golden HIR blocks after intentional changes, then inspect git diff and re-run without flag
mvn -q -pl babble-tests test -PO2 -Dtest=BatestTestCase -Dbatest.filter=compiler/jvm_interfaces.batest.md -Dbatest.updateIr=true

# Single Java JUnit class or method
mvn -q -pl babble-tests test -Dtest=JvmClassAndInterfaceBytecodeTestCase
mvn -q -pl babble-tests test -Dtest=ParserGrammarTestCase,FormatterTestCase

# Full CI parity build & 4-mode test suite (run once after narrow checks pass)
mvn -B package -PO2

# Full 4-JVM 7-scope JaCoCo aggregate coverage gate (>= 80% line & branch per scope from .batest.md alone,
# >= 90% combined with the unit-test coverage shard, or the scope's own target or branch floor in
# src/test/coverage-gate.properties, 98% for the Interpreter); add -Dbatest.updateCoverageFloors=true
# to raise the floors
mvn -q verify -Pbatest

# Aim a new case at an uncovered hotspot of babble-tests/target/batest-report/uncovered.txt in milliseconds
# (BIP041 §9): start `java -jar babble-crib/target/babble-crib-1.0-SNAPSHOT.jar` once (POST /recycle after
# each rebuild), then probe the line, method or branch arms while editing the case (add probeBaseline=src/test/batest/**
# for exact net-new branch credit over suite-missed arms and already-covered detection)
curl -sS -X POST "http://127.0.0.1:7331/crib?format=text&probeBaseline=src/test/batest/**&probe=org.babblelang.opt.HirPurity:840&probe=org.babblelang.opt.HirPurity:812:br" --data-binary @probe.batest.md
# Stop at full credit (true, or "all" for a branch) with commitReady; rerun misses on caches with probeConfirm=fresh
# The batest-coverage skill (.agents/skills/batest-coverage/SKILL.md) wraps this loop (probe.py --baseline); uncovered.txt lists each line as its probe location

# Formatter cleanliness check on all remaining .ba files
java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar -format -check examples babble-core/src/main/java/org/babblelang/axioms babble-core/src/main/resources/org/babblelang/std
```
