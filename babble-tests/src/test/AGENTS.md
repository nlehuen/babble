# Testing guidelines (`babble-tests/src/test/`)

This file is the authoritative guide for authoring, organizing, and verifying tests across Babble's test suite (`BIP009`, `BIP029`, `BIP037`). For `.batest.md` file syntax, size budgets, IR golden directives, and the manual review checklist, see [`batest/AGENTS.md`](batest/AGENTS.md).

## Default to `.batest.md` (Spec-Driven Development)

**Write `.batest.md` specification cases under `babble-tests/src/test/batest/<topic>/` by default** for every new language feature, bug fix, type/effect rule, module/session interaction, Java interop behavior, runtime edge case, compiler lowering, or optimizer transformation.

A single `.batest.md` case automatically verifies:

1. **All 4 JVM execution modes** (`interpret`, `compile -O0`, `compile -O1`, and `compile -O2` under `-PO2`/`-Pbatest`) with `HirVerifier` and `java.lang.classfile` (`ClassFile.verify`).
2. **WebAssembly 3.0 parity** (`WasmBatestTestCase`, `wasm-js -O0`, `-O1`, and `-O2`) for every portable case, plus optional `wat` golden checks (`BIP025-I5`, `BIP039`); compiled JVM runs also check optional `jvm` blocks, the JVM names (packages, classes, members) a module compiles to (`BIP065-D7`).
3. **Canonical compiler IR invariants** (`hir -O0`, `hir -O1`, `hir -O2` `before`/`final`/`after:<Pass>`) verifying inferred types, effects, algebraic properties, optimizations, and lowering (`BIP029`, `BIP039`).
4. **Grammar & formatter hygiene** — clean LL(1)/Pratt parsing (`ParserGrammarTestCase`) and idempotent formatting (`FormatterTestCase`).
5. **7-scope JaCoCo coverage gating** (`>= 80%` line and `>= 80%` branch from `.batest.md` alone across interpreter, `-O0`, `-O1`, `-O2`, shared front end, shared runtime, and stdlib via `mvn -q verify -Pbatest`, and `>= 90%` combined with the Java unit tests).

## Where coverage comes from: `.batest.md` first, Java unit tests for what Babble cannot express

**Most coverage comes from `.batest.md`.** The `-Pbatest` JaCoCo gate measures each scope three ways: from the `.batest.md` shards (`BatestTestCase` in each mode) alone, from the Java unit tests alone (one `unit-coverage` shard: every `babble-tests/src/test/java` test except the `.batest.md` runners, run once in compile `-O1`), and from both combined. Each scope needs `>= 80%` line and branch coverage from `.batest.md` alone, so every behavior a Babble program can show is specified there, and `>= 90%` combined, which the unit tests below close. [`coverage-gate.properties`](coverage-gate.properties) sets a scope's own target instead of 90%: `98%` lines and branches for the Interpreter, the slow reference every compiled mode is tested against, reached mostly through `.batest.md` and completed by Java tests of what Babble cannot drive (its standalone constructor, thread interrupts). Combined branch coverage is ratcheted toward the target: a scope still below it is held at a branch floor that only goes up. After adding tests, raise the floors with `mvn -q verify -Pbatest -Dbatest.updateCoverageFloors=true` (measured coverage minus a 0.25-point noise allowance, rounded down to 0.5%; a floor leaves the file once its scope reaches its target) and commit the file; never lower a floor. The ranked hotspots and `babble-tests/target/batest-report/uncovered.txt` list what `.batest.md` leaves uncovered; the *COVERAGE BY SOURCE* table and `summary.json` (`scopes`, `unitScopes`, `combinedScopes`) show all three. Every other engine hosted on the JVM records a profile as well (the Wasm compilers and `interpreter-babble-jvm-o2`, `BIP067-D8`); `merge-all-engines` assembles all of them into `jacoco-all-engines.exec`, whose lines credit the Shared Front-End and Shared Runtime classes, the code every engine runs, without adding classes to their denominators.

**Every case runs across the eleven-engine CI matrix (`BIP067`).** Beyond the four JVM modes and three Wasm modes, CI runs each case on the self-hosted interpreter (`examples/babblebabble`, on the JVM and on Wasm), and on the Lean Babble Core interpreter and its Featherweight verifier (`formal/`). Every engine reports every case in `outcomes-<engine>.jsonl`; `BatestEngineGate` fails on a missing record, a failure, an undeclared or stale skip, a skip declared for the wrong reason, or a pass count below `engine-support.properties`. A case an engine cannot judge says so in the spec ([`batest/AGENTS.md`](batest/AGENTS.md), `skip`), so a new skip shows up in review as a diff.

**A test that starts from Babble source code belongs in `.batest.md`.** If the input of a test is a Babble program, write it as a `.batest.md` case, even when what it checks is IR (`hir` goldens), Wasm (`wat` goldens), a diagnostic, or an effect, so long Babble strings should almost never appear in Java tests. The only exceptions are the rows of the table below whose assertion `.batest.md` cannot express (bytecode/reflection inspection, exact `line:column` tables, formatter layout, CLI/AOT/REPL/filesystem harnesses); keep their Babble snippets to a few lines, and when a missing `.batest.md` directive is the obstacle, prefer extending the `.batest.md` harness (`org.babblelang.tests.batest`) over writing Babble in Java.

**Exhaustive low-level coverage comes from Java unit tests that start from Java values.** Babble's surface syntax only reaches a subset of the combinations that the type, effect, and optimizer cores handle (types, effect sets, axioms, bounds, or HIR shapes that no program can produce today, or only through long chains of unrelated features), so very high branch coverage of those cores is often impossible from `.batest.md` alone. Close that gap with direct unit tests of the core's Java API, built from Java values (`Type`, `EffectSet`, `IntBounds`, `AxiomData.MemberAxiom`, hand-built `HirExpr`/`HirModule`, fixture Java classes) rather than from Babble source:

- **Good candidates** are self-contained algebras and analyses with no AST dependency: `TypeAlgebra`, `MatchExhaustiveness`, `OverloadSolver`, `HirConstFolder`, `HirSccpBounds`, `AxiomData`, `IntBounds`, `EGraph`. Prefer **laws over examples**: reflexivity/transitivity of relations, commutativity and upper-bound properties of joins, partitions (`narrowTarget` / `subtractType`), round trips (parse/print), fixpoint convergence, and agreement with the JVM's own semantics (folding vs Java arithmetic), checked over small generated sets of values.
- **Poor candidates** are the code generators (`Wasm*Gen`, `Wasm*Emitter`, `ClassGen`, `CallEmitter`, `HirEmitter`) and whole-program passes whose contract is a program transformation (`HirSccpPass`, `InlinePass`): their output is code, so `.batest.md` parity runs with `HirVerifier`/`ClassFile.verify` and `hir`/`wat` goldens test them better than Java goldens that churn with every codegen change.
- Put such a test in the core's own package under `babble-tests/src/test/java/` (or the owning module's `src/test/java/` for package-private access, e.g. `org.babblelang.analysis`, `org.babblelang.opt.hir`), named after the class or subsystem it tests (`TypeAlgebraTestCase`).

## When to write a Java JUnit test instead

Besides the low-level unit tests above, add or extend JUnit tests under `babble-tests/src/test/java/` (or module-local `babble-*/src/test/java/`) **only for invariants that `.batest.md` cannot observe directly**:

- **JVM bytecode, reflection & classloader internals** (`org.babblelang.backend.jvm.*`, `org.babblelang.compiler.*`, `BabbleCompilerTestCase`, `OptimizerTestCase`): `java.lang.classfile` opcode inspection (`INVOKEINTERFACE`, `INSTANCEOF`, `CHECKCAST`, zero `invokedynamic`, SROA/FBIP/GVN bytecode checks), `Class.getSuperclass()` / `Proxy.isProxyClass`, package-private `CompositeClassLoader` / `JvmClassHierarchy`, synthetic child-`ClassLoader` isolation, stack-trace line numbers, method/constant chunking.
- **Exact `line:column` & multi-diagnostic goldens**: `.batest.md` pins exact `RICH_PLAIN` compiler diagnostics (including multi-error output and `# babble session` per-input `SourceLookup`) via ```` ```diagnostic ```` blocks; reserve Java diagnostic tests (`DiagnosticRendererTestCase`, `RuntimeDiagnosticsParityTestCase`, `TypeCheckerTestCase`, `ResolverTestCase`) for rendering internals, runtime diagnostics whose column spans legitimately vary by mode/JDK, or compiler-internal APIs that `.batest.md` cannot observe directly.
- **Formatter exact layout & CLI** (`FormatterTestCase`, `BabblefmtTestCase`): exact whitespace/newline layout goldens and `-format` CLI flags (`-w`, `-l`, `-check`).
- **CLI, AOT (`babblec`), REPL terminal, filesystem modules & examples** (`MainTestCase`, `BabblecTestCase`, `ReplTestCase`, `TerminalInputTestCase`, `FileModulesTestCase`, `ModuleSourcesTestCase`, `ExamplesTestCase`): spawning fresh JREs/jars, real paths/symlinks, JLine terminal completion/transcripts, `ModuleSource` call recording, compiling `examples/`.
- **Internal data structures, axioms, printers, Wasm writer & architecture boundaries** (`org.babblelang.analysis.*`, `org.babblelang.tests.*`, `org.babblelang.tests.batest.*`): direct Java API unit tests (`EGraph`, `TypeAlgebra`, `EffectCore`, `ModalKinds`, `JavaTypeBridge`, `RangeRuntimeTestCase`, `HirCanonicalPrinter`, `BytecodeEffectAnalyzer`, `AxiomsTestCase`, `AxiomCheckerTestCase`, `WasmWriterTestCase`, `InterpreterNamespaceTest`, `ArchitectureBoundaryTestCase`, `RuntimeBoundaryTestCase`, `tests/batest/*`).

When writing a bytecode/reflection or Java-API test, **keep it strictly focused on the JVM/API assertion** — do not duplicate 3-mode behavioral parity loops or runtime error matrices that belong in `.batest.md`.

## Legacy suites & anti-patterns

- **Never add standalone `.ba` test scripts**: end-to-end language tests live in `babble-tests/src/test/batest/` (`BIP037-D2`). `babble-tests/src/test/babble/` only holds pure-Babble `std/test` unit suites (`*_test.ba`, `BIP088`), such as the stdlib host capability tests.
- **Do not embed Babble programs in Java tests** to check behavior, IR, Wasm, diagnostics, or effects: that is a `.batest.md` case (see above). Existing inline-Babble suites are legacy; migrate cases out of them rather than adding to them.
- **Do not add new behavioral/feature tests to legacy JUnit suites** (`DifferentialTestCase` inline snippets, legacy `Babble*TestCase` behavioral classes such as `BabbleExpressionsTestCase` / `BabbleFunctionsTestCase` / `BabbleObjectModelTestCase`, or old phase-named `Bip###P#*` / `Rm###P#*` classes). Put new behavioral and IR-verifiable tests in `babble-tests/src/test/batest/`.
- **Name files and classes after features or subsystems**, never after implementation phases (`Bip020P1*`, `Rm003P2*`), grab-bag buckets (`*_edges`), or numbered chunks (`*_1`, `*_2`). Never mention unimplemented `RM###` identifiers in test code, comments, filenames, or prose.

## Test suite layout

- `babble-tests/src/test/batest/`: primary specification corpus (`syntax/`, `primitives/`, `control/`, `functions/`, `objects/`, `types/`, `tensors/`, `effects/`, `modules/`, `sessions/`, `java/`, `std/`, `diagnostics/`, `debug/`, `runtime/`, `compiler/`, `zoo/`, `soundness/`, `jailbreaks/`). See [`batest/AGENTS.md`](batest/AGENTS.md).
- `babble-*/src/test/java/`: module-local package-private unit tests (e.g., `babble-core/src/test/java/org/babblelang/analysis/...`, `babble-crib/src/test/java/...`).
- `babble-backend-jvm/src/test/java/org/babblelang/backend/jvm/`: JVM bytecode/reflection & compiler internals (`CompilerClassLoaderAndLcaTestCase`, `JvmClassAndInterfaceBytecodeTestCase`).
- `babble-core/src/test/java/org/babblelang/analysis/`: direct unit tests of isolated front-end analysis cores (`TypeAlgebra`, `EffectCore`, `ModalKinds`, `JavaTypeBridge`, `AxiomData`, `AlgebraicAndTermination`).
- `babble-tests/src/test/java/org/babblelang/analysis/`: analysis tests of capabilities, bounded scalars, tensors, curated axioms, and source tokens (`CapabilityVerifierTestCase`, `BoundedScalarAlgebraTestCase`, `TensorAlgebraTestCase`, `SourceTokensParityTestCase`).
- `babble-core/src/test/java/org/babblelang/opt/hir/`: package-private optimizer internals (`HirSccpBoundsTestCase`: CVRP lattice, flow join/widening, condition refinement on hand-built HIR).
- `babble-backend-wasm/src/test/java/org/babblelang/backend/wasm/`: linker tests on hand-built `HirModule`s for what `.batest.md` cannot reach (`WasmProgramLinkerTestCase`); linking of real programs is specified in `batest/compiler/wasm_linking.batest.md`.
- `babble-tests/src/test/java/org/babblelang/tests/batest/`: `.batest.md` parser, runner, IR assertion checker, updater, Wasm parity runner (`WasmBatestTestCase`), coverage reporter (`BatestCoverageReporter`), and harness tests.
- `babble-tests/src/test/java/org/babblelang/tests/escape/`: `BIP032` Tier-3 Java/builtin axiom & `BytecodeEffectAnalyzer` soundness property suite (`AxiomSoundnessTestCase`), Tier-1/Tier-2 runtime canary + multi-mode differential oracle (`EscapeOracle`, `EscapeConfig`, `EscapeSeverity`), and Layer-1 `Boundary × Wrapper × Channel` CI smoke suite (`MatrixEscapeGenerator`, `EscapeSmokeTestCase`, single-leg gated once per Maven build). `EscapeFuzzer` runs the Layer-2 and Layer-3 generators (`TypeEffectAstGenerator`, `LaunderingAttackGenerator`, `AdversarialMutators`, `CorpusEmiMutator`) and `EscapeMinimizer`: a few fixed-seed cases in the smoke suite, and as long as you want with `-Pescape` (`EscapeSoakRunner`). A finding replays with the `-Descape.seed`/`-Descape.case` it prints.
- `babble-tests/src/test/java/org/babblelang/tests/`: focused Java-API, AOT, formatter, parser grammar, boundary, axiom, printer, stdlib property/contract, and legacy suites, plus test fixtures (`JavaClassDemo`, `NodeWasmRunner`, `BabbleTestBase`).
- `babble-cli/src/test/java/org/babblelang/repl/`: terminal line-editing & completion tests (`TerminalInputTestCase`).
- `babble-tests/src/test/java/org/babblelang/bench/`: microbenchmarks (`Benchmarks`, not a JUnit test).
- `babble-tests/src/test/coverage-gate.properties`: per-scope settings of the combined (`.batest.md` + unit tests) gate (`combined.target.interpreter=98.0` and ratcheted branch floors; raise with `-Dbatest.updateCoverageFloors=true`, never lower).
- `babble-tests/src/test/resources/`: JUnit Jupiter concurrency config (`junit-platform.properties`) and test fixtures.

## Concurrency, isolation & determinism

- **Parallel JUnit execution**: `babble-tests/src/test/resources/junit-platform.properties` runs test classes and methods concurrently inside each Surefire fork (`dynamic`, `factor = 1.0`). Any JUnit test that mutates process-global `System` properties or `System.out`/`System.err` **must** carry `@ResourceLock(Resources.GLOBAL)`.
- **Determinism**: never depend on default `ClassName@<identityHash>`, wall-clock timestamps, unordered `HashMap`/`HashSet` iteration order, host paths, or unsynchronized parallel races.
- **Cross-JDK parity**: CI runs JDK 25 LTS (`release 25`) plus a JDK 27 GA canary. Avoid depending on JDK-version-specific reflective messages outside normalized patterns.
- **No concurrent Maven runs on one workspace**: never run two `mvn` commands simultaneously against the same `target/` directory.
- **Concurrent worktree isolation**: `.mvn/maven.config` automatically isolates Maven writes into each worktree's `.m2/repository` while reading external dependencies from `~/.m2/repository` as a read-only tail (`maven.repo.local.tail`). Default `-crib` port `7331` is still host-global: when running alongside other active worktrees, pass a dedicated `--port` / `CRIB_URL` to `-crib` (verifying `GET /health`'s `root` matches `pwd`).

## Fast inner loop vs full verification

**Iterate on one narrow failing scope at a time** — never run the full CI gate on every edit. Skip Spotless during rapid edit/test cycles (`--skip-spotless` or `-Dspotless.check.skip=true`), and run `mvn spotless:apply` before committing. Use fast `./src/tools/ci_gate.sh` for broad multi-core inner-loop checks. **Before creating any non-docs PR**, (1) commit and push `origin/<branch>`, (2) run the JaCoCo coverage gate (`./src/tools/ci_gate.sh --coverage` or `mvn -q verify -Pbatest`; on `<= 2` CPUs `--coverage` auto-dispatches `maven.yml` on the pushed `origin/<branch>`), (3) hill-climb any missed coverage via `-crib` probes ([`batest-coverage`](../../../.agents/skills/batest-coverage/SKILL.md)) + `./src/tools/ci_gate.sh --coverage-scope <scope> --inspect <Classes>` (never loop `--full`), and commit and push the result, and (4) only then open the PR. Note that plain `mvn test -pl babble-tests` runs 3 sequential Surefire legs (`interpret`, `-O1`, `-O0`), so prefer single-leg `./src/tools/ci_gate.sh --skip-build --mode O1 --test ...` while iterating, and separate multiple `-Dbatest.filter` patterns with commas (`,`), never `|`. On low-CPU hosts (`<= 2` CPUs), stop local runs after `-crib` (new + neighboring `.batest.md` specs) and fast single-leg unit checks, then commit and push `origin/<branch>` and run `./src/tools/ci_gate.sh --coverage` so GitHub Actions runs the parallel 29-job matrix (~15 min; PR and `master` runs on the same git tree reuse its green result) before you open the PR:

```bash
# Tight single-mode host inner loop (~1–4s per cycle)
./src/tools/ci_gate.sh --mode interpret --batest-filter std/collections_core.batest.md --modules babble-core,babble-tests --skip-spotless
./src/tools/ci_gate.sh --skip-build --mode O1 --test TypeCheckerTestCase
./src/tools/ci_gate.sh --report-only --inspect HirEmitter,ClassGen

# Hill-climb a single remote CI failure (coverage scope, BIP067 engine gate, plugin ITs, dogfood, VS Code, formal, or JDK 27 canary)
./src/tools/ci_gate.sh --coverage-scope optimizerO2 --inspect HirSccpPass
./src/tools/ci_gate.sh --skip-build --engine-gate --formal
./src/tools/ci_gate.sh --skip-build --engine-gate --babblebabble-engines --batest-filter diagnostics/syntax_and_hints.batest.md
./src/tools/ci_gate.sh --plugin-its
./src/tools/ci_gate.sh --dogfood
./src/tools/ci_gate.sh --vscode
./src/tools/ci_gate.sh --jdk27-canary

# Fast filtered .batest.md loop on host across interpret, -O0, -O1 (add -PO2 for -O2, add WasmBatestTestCase for Wasm; comma-separated patterns)
mvn -q -pl babble-tests test -Dspotless.check.skip=true -Dtest=BatestTestCase -Dbatest.filter=types/arrays.batest.md
mvn -q -pl babble-tests test -PO2 -Dspotless.check.skip=true -Dtest=BatestTestCase,WasmBatestTestCase -Dbatest.filter=compiler/jvm_interfaces.batest.md

# Bless stale exact-golden HIR or diagnostic blocks after intentional changes, then inspect git diff and re-run without flag
mvn -q -pl babble-tests test -PO2 -Dspotless.check.skip=true -Dtest=BatestTestCase -Dbatest.filter=compiler/jvm_interfaces.batest.md -Dbatest.updateIr=true
mvn -q -pl babble-tests surefire:test@compiled-tests -Dspotless.check.skip=true -Dtest=BatestTestCase -Dbatest.filter=diagnostics/ -Dbatest.updateDiagnostics=true

# Single Java JUnit class or method (prefer single-leg --mode O1 during iteration; omit --mode for all 3 Surefire legs)
./src/tools/ci_gate.sh --skip-build --mode O1 --test JvmClassAndInterfaceBytecodeTestCase
mvn -q -pl babble-tests test -Dspotless.check.skip=true -Dtest=ParserGrammarTestCase,FormatterTestCase

# Fast multi-core inner-loop CI gate (6 parallel jobs, no JaCoCo; skip on <= 2 CPUs)
./src/tools/ci_gate.sh

# Pre-PR full CI & 7-scope JaCoCo coverage gate (push origin/<branch> first; runs in JDK 25 + Node 24 container on multi-core, or auto-dispatches maven.yml on origin/<branch> on <= 2 CPUs)
./src/tools/ci_gate.sh --coverage
mvn -B package -PO2

# Record one engine's outcomes and judge them against the specs' skip declarations (BIP067); add
# -Dbatest.updateSkips=true to the gate to bless the declarations from the records, then review the diff
mvn -q -pl babble-tests surefire:test@compiled-tests -Dtest=WasmBatestTestCase -Dbatest.record=/tmp/outcomes -Dbatest.filter=<pat>
mvn -q -Pbatest -pl babble-tests exec:java@batest-engine-gate -Dbatest.engines=compiler-wasm-o1 -Dbatest.outcomes=/tmp/outcomes -Dbatest.filter=<pat>

# Full 4-JVM 7-scope JaCoCo aggregate coverage gate (>= 80% line & branch per scope from .batest.md alone,
# >= 90% combined with the unit-test coverage shard, or the scope's own target or branch floor in
# babble-tests/src/test/coverage-gate.properties, 98% for the Interpreter); add -Dbatest.updateCoverageFloors=true
# to raise the floors
mvn -q verify -Pbatest

# Aim a new case at an uncovered hotspot of babble-tests/target/batest-report/uncovered.txt in milliseconds
# (BIP041 §9): start `java -jar babble-crib/target/babble-crib-1.0-SNAPSHOT.jar` once (POST /recycle after
# each rebuild), then probe the line, method or branch arms while editing the case (add probeBaseline=babble-tests/src/test/batest/**
# for exact net-new branch credit over suite-missed arms and already-covered detection)
curl -sS -X POST "http://127.0.0.1:7331/crib?format=text&probeBaseline=babble-tests/src/test/batest/**&probe=org.babblelang.opt.HirPurity:840&probe=org.babblelang.opt.HirPurity:812:br" --data-binary @probe.batest.md
# Stop at full credit (true, or "all" for a branch) with commitReady; rerun misses on caches with probeConfirm=fresh
# The batest-coverage skill (.agents/skills/batest-coverage/SKILL.md) wraps this loop (probe.py --baseline); uncovered.txt lists each line as its probe location

# Formatter cleanliness check on all remaining .ba files
java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar -format -check examples babble-core/src/main/java/org/babblelang/axioms babble-core/src/main/resources/org/babblelang/std babble-syntax/src/main/babble babble-lsp/src/main/babble
```
