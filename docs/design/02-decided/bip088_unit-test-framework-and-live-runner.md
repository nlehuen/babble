# BIP088: Pure-Babble Unit Test Framework (`std/test`) & Live Watch Runner

|                   |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                |
|-------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**           | 088                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                            |
| **Date**          | 2026-12-24                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                     |
| **Status**        | Decided (`BIP088-D1`–`BIP088-D10` settled; `BIP088-P1`–`BIP088-P6` planned)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                    |
| **Depends on**    | Modules ([bip005_modules.md](../04-implemented/bip005_modules.md)), WebAssembly 3.0 compilation ([bip025_compile-to-wasm.md](../04-implemented/bip025_compile-to-wasm.md)), exception handling ([bip028_exception-handling.md](../04-implemented/bip028_exception-handling.md)), `-crib` runner ([bip041_crib-server.md](../04-implemented/bip041_crib-server.md)), structured parallelism ([bip043_parallelism.md](../04-implemented/bip043_parallelism.md)), standard library ([bip051_standard-library.md](../04-implemented/bip051_standard-library.md), [bip083_stdlib-ergonomics-and-dogfood-lifting.md](../04-implemented/bip083_stdlib-ergonomics-and-dogfood-lifting.md)), multi-module Maven & plugin ([bip055_multi-module-maven-and-babble-plugin.md](../04-implemented/bip055_multi-module-maven-and-babble-plugin.md)), diagnostics & stack traces ([bip062_diagnostics-stack-traces-and-debug-info.md](../04-implemented/bip062_diagnostics-stack-traces-and-debug-info.md)), idiomatic JVM codegen ([bip065_idiomatic-jvm-codegen-and-synthetic-cleanup.md](../04-implemented/bip065_idiomatic-jvm-codegen-and-synthetic-cleanup.md)), and Babble LSP & MCP ([bip086_babble-lsp-and-wasm.md](../04-implemented/bip086_babble-lsp-and-wasm.md)) |
| **Amends**        | `-crib` server ([bip041_crib-server.md](../04-implemented/bip041_crib-server.md)), standard library ([bip051_standard-library.md](../04-implemented/bip051_standard-library.md)), and Maven plugin ([bip055_multi-module-maven-and-babble-plugin.md](../04-implemented/bip055_multi-module-maven-and-babble-plugin.md))                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                        |
| **Scope**         | Zero-grammar-change pure-Babble unit test framework split into Layer-1 `std/test` (`wasm-bare`-clean, zero host imports) and Layer-3 `std/test/host` (snapshots, `tempDir`, standalone CLI runner); single canonical `export def suite = test.suite(...)` DSL with `Context`-only `t.assert*`/`t.expect*` assertions, `s.each` tables, `s.property` with integrated choice-stream shrinking, and `host.assertSnapshot`; static `*_test.ba` discovery with synthetic harness generation across JVM and Wasm 3.0; file-level parallelism across warm `CribWorkerPool` workers + opt-in `BIP043` `threadsafe` `s.parallel(...)`; live watch runner (`babble -test --watch` and `babble-crib --watch`) monitoring a directory tree with dependency-prioritized full runs, structured JSON snapshot endpoint (`GET /api/results`), Server-Sent Events stream (`GET /api/events`), CSRF-guarded interactive actions (`POST /api/rerun`, path-confined `POST /api/snapshots/update`), and a strict-CSP self-contained HTML dashboard; plus Maven `babble:test`, opt-in `--coverage` via JaCoCo, and a follow-up JUnit Platform `TestEngine`.                                                                                                                          |
| **Compatibility** | Purely additive with zero grammar, parser, type-system, or runtime-boundary changes. Preserves `java.base`-only `babble-runtime` (`RuntimeBoundaryTestCase`), 9-module Maven reactor (`ArchitectureBoundaryTestCase`), `wasm-bare` zero-import purity for Layer-1 `std/test`, and unconditional `Origin` refusal on `POST /crib` (`BIP041-D5`). Strictly complementary to `.batest.md` (`BIP029`, `BIP067`): `.batest.md` specifies and tests the Babble language/compiler/runtime, whereas `BIP088` tests Babble applications and libraries.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  |

---

## 1. Motivation & Observed Patterns Across the Repository

Babble's `.batest.md` harness ([BIP029](../04-implemented/bip029_batest-v2-and-ir-goldens.md), [BIP067](../04-implemented/bip067_eleven-engine-batest-matrix.md)) is purpose-built for **compiler and runtime specification testing**: self-contained Markdown snippets verified across 11 engines with `hir`, `wat`, `jvm`, `diagnostic`, and `stacktrace` goldens. It is deliberately not a general-purpose application unit test framework.

Meanwhile, Babble now hosts five substantial dogfood projects totaling over 45,000 LOC of real multi-module `.ba` code. Auditing how every dogfood project tests itself today exposes recurring boilerplate, awkward workarounds, and clear idiomatic patterns:

### 1.1 Empirical Survey of Dogfood & Build Tooling

|                                                         Project / Component                                                          |                                                                                        Current Test Pattern                                                                                        |                                                                           Observed Strengths to Preserve                                                                           |                                                                                                                                                Observed Pain Points to Eliminate                                                                                                                                                |
|--------------------------------------------------------------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| [`examples/doom/`](../../../examples/doom/) (`tests/harness.ba`, `selftest.ba`, 9 `*_test.ba` suites)                                | Hand-rolled 308-LOC pure-Babble `TestRunner` (`beginSuite`, `run`, `--filter`, `--list`, `--verbose`), 151-LOC `selftest.ba` registry, `fuzz_soak_test.ba`, and `tests/run_tests.mjs` orchestrator | Idiomatic capability mocking (`RecordingPlatform implements game.HostPlatform`); suite grouping; deterministic seeded fuzz/soak loops (`DoomRng`); cross-target Wasm 3.0 execution | Manual registration of every `*_test.ba` in `selftest.ba`; type-specific assertion sprawl (`assertEqInt`, `assertEqBool`, `assertEqStr`); verbose `fn io (): void -> (... null)` ceremony; no `beforeEach`/`afterEach`, parameterized tables, structured diffs, soft assertions, parallel execution, JSON output, or watch mode |
| [`examples/raytracer/`](../../../examples/raytracer/) (`selftest.ba`, `assets/scene.ppm`)                                            | Monolithic 518-LOC sequential script using built-in `assert(cond, msg)` plus byte-identical PPM golden check                                                                                       | Runs identically across `interpret`, `-O0`, `-O1`, `-O2`, and `wasm-js`; verifies statistical integrals and exact scene golden output                                              | Fail-fast on first assertion; zero test names, filtering, isolation, timing, or failure diffs; cannot run subsets or watch while editing a single geometry module                                                                                                                                                               |
| [`babble-zstd/`](../../../babble-zstd/) (`wasm_selftest.ba`, 5 JUnit classes)                                                        | 185-LOC monolithic `wasm_selftest.ba` for Wasm + 5 Java JUnit suites (`ZstdMultiModeParityTestCase`, `ZstdDifferentialTestCase`, etc.)                                                             | 6-mode parity (`interpret`, `-O0`, `-O1`, `-O2`, `wasm-bare` zero-import check, Node `wasm-js`); JaCoCo line/branch coverage over `babble.zstd.*`; large binary round-trip corpus  | Forced into Java JUnit boilerplate just to get multi-mode parity, `@Test` discovery, Surefire XML, byte-array equality diffs, and JaCoCo coverage                                                                                                                                                                               |
| [`babble-llm/`](../../../babble-llm/) (`LlmInferTestCase.java`)                                                                      | 2,331-LOC Java JUnit class embedding multi-line Babble driver strings inside Java text blocks                                                                                                      | `@TempDir` lifecycle for synthetic GGUF files; bit-identical float logit & token parity across `interpret`, `-O0`, `-O1`, `-O2`                                                    | Inline Babble strings in Java lose LSP diagnostics (`BIP086`), formatter checks (`babble -format`), and fast edit-run loops                                                                                                                                                                                                     |
| [`examples/babblebabble/`](../../../examples/babblebabble/) (20 `wasm-bare`-clean modules)                                           | Java JUnit suites driving compiled JVM and Wasm builds                                                                                                                                             | Strict `wasm-bare` zero-host-import purity on all 20 core modules                                                                                                                  | No pure-Babble unit test library can be imported by `wasm-bare`-clean core modules unless the test core itself sits in Layer 1                                                                                                                                                                                                  |
| [`babble-maven-plugin/`](../../../babble-maven-plugin/) ([BIP055](../04-implemented/bip055_multi-module-maven-and-babble-plugin.md)) | `babble:test-compile` compiles `src/test/babble/` into `target/test-classes`, plus `CompileManifest` reverse-dependency graph                                                                      | Fast incremental per-module compilation with reverse-dependency invalidation                                                                                                       | Ships `babble:test-compile` with **no `babble:test` goal** to discover or execute pure-Babble tests                                                                                                                                                                                                                             |

### 1.2 Why a Live Watch Runner Belongs in the Same Proposal

During day-to-day Babble development, running tests via `mvn test` pays 10–30 s of Maven + cold JVM + ANTLR + axiom + JIT startup on every edit — the exact bottleneck `-crib` ([BIP041](../04-implemented/bip041_crib-server.md)) solved for `.batest.md` trials (achieving ~10–50 ms per trial in a warm, poison-audited worker JVM pool).

Extending `babble-crib`'s warm worker pool with a recursive directory watcher, a structured JSON results endpoint, a Server-Sent Events (SSE) push stream, and a self-contained live-refreshed HTML dashboard gives every Babble developer a **Vitest-class sub-100 ms edit-test feedback loop** with zero external runtime dependencies.

---

## 2. State of the Art (SOTA) Survey

Surveying modern unit test frameworks and live runners clarifies which patterns compose naturally with Babble's static types, 2×3 capabilities ([BIP053](../04-implemented/bip053_unified-capabilities-alias-heap-and-typed-tree.md)), inferred effects ([BIP052](../04-implemented/bip052_unified-call-contract-and-effect-checker.md)), structured parallelism ([BIP043](../04-implemented/bip043_parallelism.md)), and multi-target compilation:

|             Framework / Language             |                                            Authoring & Discovery                                             |                                              Assertions & Diffs                                              |                                                        Parameterized, Property & Snapshots                                                         |                                             Concurrency & Isolation                                              |                                                                              Watch Mode, JSON & Live UI                                                                               |
|----------------------------------------------|--------------------------------------------------------------------------------------------------------------|--------------------------------------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Vitest** (JS/TS)                           | `describe`/`test` DSL + `*.test.ts` file glob                                                                | `expect(a).toEqual(b)` + soft `expect.soft`; rich structural/string diffs                                    | `test.each` tables; `toMatchSnapshot` + `--update` (`u` hotkey)                                                                                    | Worker-thread/process pool per file; sequential inside file by default                                           | Gold standard: dependency-graph watch mode, JSON reporter, built-in live HTML `--ui` over WS/HTTP                                                                                     |
| **Go `testing`**                             | `*_test.go` + `func TestX(t *testing.T)` + `t.Run` subtests                                                  | `t.Error`/`t.Fatal` bound strictly to `t` (no ambient globals); `t.Cleanup`, `t.TempDir`, `t.Log`            | Table-driven loops + built-in `testing.F` fuzzing                                                                                                  | Package-level parallel; explicit `t.Parallel()` opt-in                                                           | `go test -json` NDJSON event stream; no built-in HTML UI                                                                                                                              |
| **Rust `cargo test` / `cargo-nextest`**      | `#[test]` attribute; process-per-test in `nextest`                                                           | `assert_eq!` panic macros                                                                                    | External crates (`rstest`, `proptest`, `insta`)                                                                                                    | Parallel by default; `nextest` provides strict per-test process timeouts & crash recovery                        | Fast terminal + JUnit XML / JSON; external watch (`cargo-watch`)                                                                                                                      |
| **Zig `test`**                               | First-class `test "name" { ... }` blocks; leak-checked `std.testing.allocator`                               | `std.testing.expectEqual` returning errors                                                                   | Manual loops                                                                                                                                       | Single binary test runner                                                                                        | Minimal CLI; no built-in watch UI                                                                                                                                                     |
| **Hypothesis / Hedgehog** (Python / Haskell) | Decorator/combinator property tests                                                                          | Shrunk minimal counterexample + replay seed                                                                  | **Integrated shrinking** (choice-stream / rose-tree shrinking works automatically across `flatMap`)                                                | Per-test deterministic replay                                                                                    | Seed database & replay CLI                                                                                                                                                            |
| **Swift Testing**                            | `@Test` / `@Suite` macros                                                                                    | `#expect` (soft) vs `#require` (fatal/unwrapping)                                                            | `@Test(arguments: ...)` parameterized suites                                                                                                       | Parallel by default                                                                                              | Structured JSON event stream + Xcode UI                                                                                                                                               |
| **JUnit 5 Platform** (JVM)                   | `@Test`, `@Nested`, `@ParameterizedTest`, `@TempDir`, `TestEngine` SPI                                       | `Assertions.assertEquals` / `assertAll`                                                                      | `@MethodSource` / `jqwik` extension                                                                                                                | Opt-in concurrent execution + `@ResourceLock`                                                                    | Surefire XML + native IntelliJ/VS Code + JaCoCo                                                                                                                                       |
| **Babble (`BIP088`)**                        | Zero-grammar `export def suite = test.suite(...)` in `*_test.ba` + static synthetic harness (JVM & Wasm 3.0) | **`Context`-only `t.assert*` (fatal) & `t.expect*` (soft)**; structured diffs; `t.cleanup`, `t.log`, `t.rng` | `s.each` tables + `s.property` (Hypothesis-style integrated choice-stream shrinking) in Layer 1; `host.assertSnapshot` + `host.tempDir` in Layer 3 | **File-level parallelism across warm `CribWorkerPool` workers** + opt-in `BIP043` `threadsafe` `s.parallel(...)` | `babble -test --watch` / `babble-crib --watch`: dependency-prioritized full runs, `GET /api/results` JSON, `GET /api/events` SSE, CSRF-guarded rerun/snapshot UI, opt-in `--coverage` |

### Five Architectural Lessons Applied to Babble

1. **Context-bound assertions align with `BIP028` and `BIP051`:** Putting `t.assert*` and `t.expect*` strictly on `t: mut test.Context` (Go `testing.T` style) eliminates ambient global state, records soft failures with zero exception overhead (`BIP028`), provides exact assertion counters, and guarantees that even a user `try ... catch _: exception` cannot silently hide a recorded failure.
2. **A strict Layer-1 / Layer-3 split unlocks `wasm-bare` testing:** Mirroring `std/ffi` vs `std/ffi/*` ([BIP051](../04-implemented/bip051_standard-library.md)), keeping `std/test` strictly in Layer 1 (`wasm-bare`-clean, zero host imports) while placing filesystem/clock/CLI helpers in Layer-3 `std/test/host` means pure libraries (`babble-zstd`, `examples/babblebabble`, future bare-metal native `BIP050-P5`) can compile and run tests anywhere.
3. **Hypothesis-style choice-stream shrinking gives full property-testing power in ~300 LOC:** Shrinking the underlying PRNG choice tape automatically shrinks compound values produced by `map`, `flatMap`, and `filter` without writing manual shrinkers per record or collection type.
4. **File-level worker isolation + `BIP043` `s.parallel` prevents flaky suites:** Running `*_test.ba` files in parallel across warm `CribWorkerPool` worker JVMs gives Vitest/`nextest`-grade process isolation (surviving hangs, OOMs, and `System.exit`), while intra-suite `s.parallel(...)` leverages Babble's static `threadsafe`/`Sync` checker to guarantee data-race-free concurrency without locks.
5. **Warm workers + SSE + strict-CSP HTML give Vitest-UI ergonomics with zero new Maven deps:** `jdk.httpserver` and `jackson-jr` are already in `babble-crib`, enabling sub-100 ms incremental feedback, streaming SSE updates, and an offline single-origin HTML dashboard without adding Netty, Jetty, WebSockets, or npm build chains.

---

## 3. Settled Design Decisions (`BIP088-D1`–`BIP088-D10`)

|     Decision     |                                                                                                    Choice                                                                                                    |                                                                                                                                                                                                                                                                     Rationale                                                                                                                                                                                                                                                                     |
|------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **`BIP088-D1`**  | **Public two-module split: Layer-1 `std/test` (`wasm-bare`-clean) + Layer-3 `std/test/host`**                                                                                                                | Extends `BIP051-D1` / `BIP083-D1`'s 14-module DAG with Layer-1 `std/test` (depends only on `std/atoms`, `std/math`, `std/text`, `std/collections`, `std/cli`; zero host imports) and Layer-3 `std/test/host` (depends on `std/test`, `std/time`, `std/sys`, `std/io`; provides `tempDir`, `assertSnapshot`, `runMain`, `Stopwatch`). Internal helpers live in `std/internal/test_*.ba` so every file stays well under the 1,250-LOC soft limit.                                                                                                   |
| **`BIP088-D2`**  | **Zero-grammar-change structured `export def suite = test.suite(...)` DSL only + static `*_test.ba` discovery**                                                                                              | Keeps `Babble.g4`, `babble/syntax/` (`BIP086`), `Formatter`, and Lean formal models untouched. Committing to one uniform suite DSL eliminates dual-style fragmentation, maps 1-to-1 to the HTML tree, JUnit XML, and LSP CodeLens, and supports both JVM and WebAssembly 3.0 via compiler-generated synthetic harness modules with zero runtime reflection.                                                                                                                                                                                       |
| **`BIP088-D3`**  | **`Context`-only assertions & expectations (`t.assert*` and `t.expect*`, Go `testing.T` style)**                                                                                                             | Zero ambient global state; every assertion is a method on `t: mut test.Context`. `t.expect*` records a structured `Failure` (with expected/actual diff) on `t` and returns `bool` without throwing (`BIP028`). `t.assert*` records the same `Failure` on `t` first and then raises an internal `TestAbort` caught by the suite runner, so even user `catch _: exception` cannot mask a failed test. Also provides `t.run`, `t.skip`, `t.log`, `t.cleanup` (LIFO), `t.rng(seed)`, and exact assertion counters.                                    |
| **`BIP088-D4`**  | **Full batteries-included v1 primitives: `s.each`, `s.property` with integrated choice-stream shrinking, and `host.assertSnapshot`**                                                                         | Directly covers every observed dogfood pattern: table-driven cases (`doom`, `zstd`), randomized fuzz/property testing (`doom/fuzz_soak_test.ba`, `zstd`) with Hypothesis-style automatic shrinking and `--seed` replay in Layer-1 `std/test`, and text/binary snapshots (`raytracer/assets/scene.ppm`, `doom` frames) with `--update-snapshots` in Layer-3 `std/test/host`.                                                                                                                                                                       |
| **`BIP088-D5`**  | **File-level parallelism across warm `CribWorkerPool` workers + opt-in `BIP043` `threadsafe` `s.parallel(...)`**                                                                                             | Each `*_test.ba` file runs in an isolated warm worker JVM (or `WasmExecWorker`), keeping `beforeAll`/`beforeEach` mutable fixtures deterministic inside a suite while saturating host cores across files. Inside a suite, `s.parallel(...)` requires `threadsafe` test bodies verified statically by `BIP043`. The runner captures per-test `stdout`/`stderr`, measures wall-clock duration externally (so Layer-1 tests get timing without importing `std/time`), and filters internal `std/test` frames out of `BIP062` demangled stack traces. |
| **`BIP088-D6`**  | **Fast `-O1` default + `--modes`/`--parity` CLI flags + optional `babble-test.json` & `pom.xml` auto-discovery**                                                                                             | Interactive runs and watch mode default to compiled `-O1` for sub-100 ms turnaround. Multi-mode parity (`--modes=interpret,O0,O1,O2,wasm-O2 --parity`) is one flag away. Configuration precedence is strictly `CLI flags > babble-test.json > pom.xml > built-in defaults` (mirroring `BIP086-D7` build-independent workspace discovery).                                                                                                                                                                                                         |
| **`BIP088-D7`**  | **Shared runner hosted in `babble-crib` (zero new reactor modules), exposed via `babble -test [--watch]` and `babble-crib --watch <dir>`**                                                                   | Adds `org.babblelang.testrunner.*` to `babble-crib` (reusing `CribWorkerPool`, `CribServer`, `WasmExecWorker`, and `jackson-jr`), and lets `babble-cli` and `babble-maven-plugin` depend on `babble-crib`. Keeps the reactor at 9 modules with zero cycles and keeps `babble-runtime` strictly `java.base`-only.                                                                                                                                                                                                                                  |
| **`BIP088-D8`**  | **Recursive `WatchService` with dependency-prioritized full runs on every change (opt-in `--affected-only`)**                                                                                                | Monitors the project tree recursively (`100 ms` debounce, ignoring `target/`, `.git/`, `.m2/`, `node_modules/`, editor swap files). On any change, cancels any in-flight `runId` generation and runs **all** tests, ordering transitively affected `*_test.ba` files **first** via the cached `import(...)` reverse-dependency graph so edited-module feedback streams in `< 100 ms` while full-suite safety completes immediately behind. Supports `--affected-only` for very large repos.                                                       |
| **`BIP088-D9`**  | **Live HTTP JSON API (`GET /api/results`), SSE stream (`GET /api/events`), CSRF-guarded interactive actions (`POST /api/rerun`, path-confined `POST /api/snapshots/update`), and strict-CSP HTML dashboard** | Serves a self-contained, zero-CDN, strict-CSP (`default-src 'self'`) HTML5 dashboard (`GET /`, `/app.js`, `/app.css`) with live SSE updates and polling fallback. Mutating endpoints require a per-session `X-Babble-Test-Token` + `Sec-Fetch-Site: same-origin` + strict loopback `Host` header (`127.0.0.1` default). Snapshot updates are real-path-confined strictly inside `<root>/**/__snapshots__/**`. Existing `POST /crib` retains its unconditional `Origin` header refusal (`BIP041-D5`).                                              |
| **`BIP088-D10`** | **Maven `babble:test` goal + opt-in `--coverage` via JaCoCo (rendered in JSON & HTML) + follow-up JUnit Platform `TestEngine`**                                                                              | `babble:test` runs in Maven's `test` phase, emits Surefire-compatible `TEST-*.xml` + JSON reports, and works for both JVM and Wasm-only `pom` projects (`examples/doom`) as well as JaCoCo-gated builds (`babble-zstd`). Standalone `babble -test --coverage` attaches the JaCoCo agent to JVM workers and maps line/branch metrics back to `.ba` files via `BIP062` SMAP metadata for JSON and HTML display. A follow-up `BabbleTestEngine` (`BIP088-P5b`) enables native Surefire/IntelliJ discovery for mixed Java+Babble repos.               |

### Updated Acyclic `std/` Dependency DAG (`BIP088-D1`)

```mermaid
flowchart TD
    L0["Layer 0: std/atoms"]
    L1M["Layer 1: std/math"]
    L1T["Layer 1: std/text"]
    L1C["Layer 1: std/collections"]
    L1F["Layer 1: std/func"]
    L1B["Layer 1: std/binary"]
    L1H["Layer 1: std/hash"]
    L1CLI["Layer 1: std/cli"]
    L1TEST["Layer 1 (NEW): std/test"]
    L2SYS["Layer 2: std/sys"]
    L2TIME["Layer 2: std/time"]
    L2FFI["Layer 2: std/ffi"]
    L3IO["Layer 3: std/io"]
    L3NET["Layer 3: std/net"]
    L3PAR["Layer 3: std/parallel"]
    L3TESTH["Layer 3 (NEW): std/test/host"]

    L1M --> L0
    L1T --> L0
    L1C --> L0
    L1F --> L1C
    L1B --> L1M
    L1B --> L1T
    L1H --> L1M
    L1CLI --> L1T
    L1CLI --> L1C
    L1TEST --> L1M
    L1TEST --> L1T
    L1TEST --> L1C
    L1TEST --> L1CLI
    L2SYS --> L1C
    L2SYS --> L1T
    L2SYS --> L2FFI
    L2TIME --> L2SYS
    L3IO --> L1B
    L3IO --> L1T
    L3IO --> L1C
    L3IO --> L2SYS
    L3NET --> L3IO
    L3NET --> L2TIME
    L3PAR --> L1F
    L3PAR --> L2SYS
    L3TESTH --> L1TEST
    L3TESTH --> L2TIME
    L3TESTH --> L2SYS
    L3TESTH --> L3IO
```

---

## 4. `std/test` (Layer 1) & `std/test/host` (Layer 3) API Specification

### 4.1 Module Layout (Obeying the 1,250-LOC Soft Limit)

All standard-library test modules are 100% pure Babble under `babble-core/src/main/resources/org/babblelang/std/`:

- `std/test.ba` (Layer 1 public facade): `suite`, `Suite`, `Context`, `Gen`, `Failure`, `Diff`, `RunOptions`, `RunReport`, `run`.
- `std/internal/test_assert.ba` (Layer 1): diff formatting (strings, records, collections, byte-array/slice hex+offset diffs, float/double tolerances, tensor diffs) and `Context` assertion/expectation implementation.
- `std/internal/test_gen.ba` (Layer 1): deterministic `ChoiceTape` PRNG + `Gen of T` combinators + Hypothesis-style integrated choice-stream shrinker.
- `std/internal/test_runner.ba` (Layer 1): pure in-memory suite tree execution, hook lifecycle (`beforeAll`/`afterAll`/`beforeEach`/`afterEach`), tag/name filtering, `TestAbort` handling, and structured `RunReport` builder.
- `std/test/host.ba` (Layer 3 public host bridge): `tempDir`, `assertSnapshot`, `expectSnapshot`, `runMain` (built on `std/cli`, `std/time.Stopwatch`, `std/io`, `std/sys`), and `HostHooks` SPI wired automatically by `babble -test` / `babble-crib`.

### 4.2 Authoring Surface (`BIP088-D2`)

Every test file (`*_test.ba`) exports one canonical `Suite` binding (by convention `export def suite = test.suite(...)`; multiple exported `test.Suite` bindings in one file are also discovered in declaration order):

```babble
def math = import("std/math")
def test = import("std/test")
def tables = import("../math/tables.ba")

export def suite = test.suite("math", fn (s: mut test.Suite): void -> (
    s.test("fast trig quadrants and wrapping", fn (t: mut test.Context): void -> (
        var deg = -720
        while deg <= 720 do (
            def rad = tables.degToRad(deg)
            t.expectNear(math.sin(rad), tables.fastSin(rad), 0.005, "fastSin(" + deg + ")")
            t.expectNear(math.cos(rad), tables.fastCos(rad), 0.005, "fastCos(" + deg + ")")
            deg += 15
        )
    ))

    s.each(
        "posMod table",
        list((0, 7, 0), (-1, 7, 6), (-11, 7, 3), (5, 0, 0)),
        fn (t: mut test.Context, row: tuple of (int, int, int)): void -> (
            def (a, m, expected) = row
            t.assertEq(expected, tables.posMod(a, m), "posMod(" + a + ", " + m + ")")
        )
    )

    s.describe("RNG determinism", fn (g: mut test.Suite): void -> (
        var rng = tables.DoomRng()

        g.beforeEach(fn (t: mut test.Context): void -> (
            rng = tables.DoomRng()
            rng.reset(42)
        ))

        g.test("state snapshot restores identical sequence", fn (t: mut test.Context): void -> (
            for _ in 0..<25 do (
                def b = rng.nextByte()
                t.assertTrue(b >= 0 and b <= 255)
            )
            def snap = rng.getState()
            def expected = rng.nextByte()
            rng.reset(snap)
            t.assertEq(expected, rng.nextByte(), "restored nextByte")
        ))
    ))

    # Opt-in intra-suite parallelism statically verified data-race-free by BIP043:
    s.parallel("pure geometry", fn (p: mut test.Suite): void -> (
        p.test("cross2d orientation", fn threadsafe (t: mut test.Context): void -> (
            t.assertTrue(tables.cross2d(0.0, 0.0, 10.0, 0.0, 5.0, 2.0) > 0.0)
            t.assertTrue(tables.cross2d(0.0, 0.0, 10.0, 0.0, 5.0, -2.0) < 0.0)
        ))
        p.test("dist2d 3-4-5", fn threadsafe (t: mut test.Context): void -> (
            t.assertNear(5.0, tables.dist2d(1.0, 2.0, 4.0, 6.0), 0.0001)
        ))
    ))
))
```

### 4.3 `Suite` API (`std/test`)

|                                     Method                                     |                                                                                                                                           Signature / Semantics                                                                                                                                            |
|--------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `test.suite(name, build)`                                                      | Creates a named root `Suite` by invoking `build(s: mut Suite): void`.                                                                                                                                                                                                                                      |
| `s.describe(name, build)`                                                      | Registers a nested sub-suite inheriting parent `beforeEach`/`afterEach` hooks and tags.                                                                                                                                                                                                                    |
| `s.test(name, body)`                                                           | Registers a test case (`body: fn io (t: mut Context): void`; accepts `pure`, `threadsafe`, or `io` closures).                                                                                                                                                                                              |
| `s.parallel(name, build)`                                                      | Creates a parallel group whose `p.test(name, body)` requires `fn threadsafe (t: mut Context): void`, statically enforced by `BIP043` (`Send`/`Sync`) so concurrent test execution inside one JVM is provably data-race-free.                                                                               |
| `s.each of R (name, rows, body)`                                               | Parameterized / table-driven test registering one subtest per row in `rows: Iterable of R` (formatted as `<name>[#i]` or with an optional `label: fn (R): string`).                                                                                                                                        |
| `s.property of A (name, gen, body, trials = 100, seed = 0L, maxShrinks = 200)` | Runs `trials` randomized iterations drawing `A` from `gen: Gen of A` over a deterministic `ChoiceTape`. On failure, runs the integrated choice-stream shrinker to find a minimal counterexample and records `{seed, trial, shrinkSteps, shrunkInput}` on the failure report for exact `--seed <N>` replay. |
| `s.beforeAll(fn)` / `s.afterAll(fn)`                                           | Suite-level setup/teardown running once around all cases in `s` (`afterAll` always runs via `finally`, even if a test fails).                                                                                                                                                                              |
| `s.beforeEach(fn)` / `s.afterEach(fn)`                                         | Per-test setup/teardown running around every test in `s` and nested `describe` blocks (outer-to-inner for `beforeEach`, inner-to-outer for `afterEach`).                                                                                                                                                   |
| `s.tag(tags: string...)`                                                       | Attaches filterable tags (e.g., `"slow"`, `"fuzz"`, `"soak"`, `"wasm"`) to the suite or next test (`--tag`, `--exclude-tag`).                                                                                                                                                                              |
| `s.skip(reason, name, body)`                                                   | Marks a test or sub-suite statically skipped with an explicit reason shown in CLI/JSON/HTML output.                                                                                                                                                                                                        |

### 4.4 `Context` API — `Context`-Only Assertions & Utilities (`BIP088-D3`)

Every assertion and expectation is a method on `t: mut test.Context`. Each assertion comes in a **fatal** form (`t.assert*`, records the failure on `t` and raises internal `TestAbort`) and a **soft** form (`t.expect*`, records the failure on `t` and returns `bool` without throwing):

|                                     Fatal (`t.assert*`)                                      |                 Soft (`t.expect*`)                  |                                                                                         Behavior & Failure Diff                                                                                         |
|----------------------------------------------------------------------------------------------|-----------------------------------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `t.assertTrue(cond, msg = "")`                                                               | `t.expectTrue(cond, msg = "")`                      | Checks `cond == true`.                                                                                                                                                                                  |
| `t.assertFalse(cond, msg = "")`                                                              | `t.expectFalse(cond, msg = "")`                     | Checks `cond == false`.                                                                                                                                                                                 |
| `t.assertEq of T (expected, actual, msg = "")`                                               | `t.expectEq of T (expected, actual, msg = "")`      | Structural `==` equality; formats line-by-line string diffs, field diffs for records, element diffs for `list`/`set`/`map`, and scalar values.                                                          |
| `t.assertNotEq of T (unexpected, actual, msg = "")`                                          | `t.expectNotEq of T (unexpected, actual, msg = "")` | Checks `unexpected != actual`.                                                                                                                                                                          |
| `t.assertSame(expected, actual, msg = "")`                                                   | `t.expectSame(expected, actual, msg = "")`          | Identity equality via built-in `same(expected, actual)`.                                                                                                                                                |
| `t.assertNull(actual, msg = "")`                                                             | `t.expectNull(actual, msg = "")`                    | Checks `actual == null`.                                                                                                                                                                                |
| `t.assertNotNull of T (actual: T?, msg = ""): T`                                             | `t.expectNotNull of T (actual: T?, msg = ""): bool` | Fatal form returns narrowed non-null `T` directly (`def hit = t.assertNotNull(sphere.hit(...))`), eliminating `if hit == null then (...)` boilerplate from `examples/raytracer/selftest.ba`.            |
| `t.assertNear(expected, actual, eps = 1e-9, relEps = 0.0, msg = "")`                         | `t.expectNear(...)`                                 | Overloaded for `double` and `float`; explicitly rejects `NaN` (`math.isNaN`) and checks `abs(expected - actual) <= max(eps, relEps * max(abs(expected), abs(actual)))`.                                 |
| `t.assertBytesEq(expected, actual, msg = "")`                                                | `t.expectBytesEq(...)`                              | Overloaded for `array of byte` and `slice of byte`; uses `BIP077-I4` `mismatch` fast path and formats a hex dump centered on the first mismatching offset.                                              |
| `t.assertArrayEq of T (expected, actual, msg = "")`                                          | `t.expectArrayEq of T (...)`                        | Element-wise array/slice equality reporting length mismatch or first mismatching index + window.                                                                                                        |
| `t.assertTensorNear(expected, actual, eps = 1e-5, msg = "")`                                 | `t.expectTensorNear(...)`                           | Shape equality + max absolute error & failing coordinate for `BIP033` `tensor`s (`babble-llm`).                                                                                                         |
| `t.assertContains(haystack, needle, msg = "")`                                               | `t.expectContains(...)`                             | Overloaded for `string` substring and `Iterable` / `map` membership (`BIP038`).                                                                                                                         |
| `t.assertSize(expected, collection, msg = "")`                                               | `t.expectSize(...)`                                 | Checks `.size()` / `.length()` with expected vs actual count.                                                                                                                                           |
| `t.assertThrows(body: fn calling ... (): void, expectedSubstring = "", msg = ""): exception` | —                                                   | Invokes `body()` forwarding its effects (`BIP017` `fn calling body`), fails if no exception is thrown or `expectedSubstring` does not match, and returns the caught `exception` for further inspection. |
| `t.fail(msg)`                                                                                | `t.recordFailure(msg)`                              | Unconditional fatal or soft failure.                                                                                                                                                                    |

**Additional `Context` methods:**

- `t.run(subName: string, body: fn io (sub: mut test.Context): void): void` — dynamic nested subtests (Go `t.Run` style), inheriting filter matching (`suite::test::subName`).
- `t.skip(reason: string): void` — skips the remaining body of the current test (aborts via internal `TestSkip`, marked `SKIPPED` unless a failure was already recorded).
- `t.log(msg: string): void` — appends a buffered diagnostic message attached to the test's JSON/HTML entry and printed to terminal only on failure or `--verbose`.
- `t.cleanup(action: fn io (): void): void` — registers a LIFO teardown callback guaranteed to run after the test body finishes, even on assertion abort or uncaught exception.
- `t.rng(seed: long = 0L): mut test.TestRng` — deterministic Layer-1 PRNG (`seed == 0L` derives a reproducible seed from the test's full name + run seed and logs it automatically on failure).
- `t.failed(): bool`, `t.assertionsPassed(): int`, `t.assertionsFailed(): int`.

**Why `catch _: exception` cannot hide a failure (`BIP088-D3`):**
Every `t.assert*` call appends its structured `Failure` record to `t`'s failure list *before* raising `TestAbort`. Even if user code catches `exception` broadly and returns normally, the runner checks `t.assertionsFailed() > 0` after the body finishes and still marks the test `FAILED` with every recorded diff intact.

### 4.5 Integrated Choice-Stream Shrinking (`Gen of T` in `std/test`, `BIP088-D4`)

Instead of requiring separate shrinker combinators for every user record or ADT, `std/internal/test_gen.ba` implements **Hypothesis-style choice-stream shrinking** in ~300 LOC of pure Layer-1 Babble:

1. A `ChoiceTape` is a mutable sequence of bounded integer draws (`drawInt(lo, hi)`, `drawBits(n)`). During random generation, each draw pulls from the seeded `TestRng` and appends its value to the tape.
2. Any `Gen of T` is simply a pure function `fn (tape: mut ChoiceTape): T` — so `Gen.intRange(lo, hi)`, `Gen.doubleRange(lo, hi)`, `Gen.bool()`, `Gen.char(lo, hi)`, `Gen.bytes(minLen, maxLen)`, `Gen.string(minLen, maxLen)`, `Gen.listOf(elemGen, minLen, maxLen)`, `Gen.oneOf(gens...)`, `.map(...)`, `.flatMap(...)`, `.filter(...)`, and `.zip(...)` compose freely with **zero per-type shrinker boilerplate**.
3. When `body(t, value)` fails on trial `k`, the shrinker replays `gen` against systematically simplified copies of the recorded `ChoiceTape` (zeroing/halving individual draws, deleting contiguous slices for variable-length lists/bytes/strings, lexicographically reducing remaining draws) up to `maxShrinks`, keeping any tape that still reproduces a failure and reporting the minimal shrunk value alongside the original `seed` and `trial`.

Example replacing `examples/doom/tests/fuzz_soak_test.ba` mutation boilerplate:

```babble
def test = import("std/test")
def wad = import("../wad/wad.ba")

export def suite = test.suite("wad_fuzz", fn (s: mut test.Suite): void -> (
    def rawBytes = test.Gen.bytes(0, 4096)

    s.property("WadArchive.parse never crashes with unhandled errors", rawBytes, fn (t: mut test.Context, data: array of byte): void -> (
        try (
            def _ = wad.WadArchive.parse(freeze(data))
        ) catch e: exception (
            # Expected rejection on malformed WAD headers is fine; verify message is non-empty
            t.assertTrue(string(e).length() > 0)
        )
    ), trials: 250, seed: 0xD00M_2026L)
))
```

### 4.6 Host Extensions (`std/test/host`, Layer 3)

For tests targeting JVM or `wasm-js` that need OS filesystems, snapshot goldens, or standalone executable main scripts:

```babble
def io = import("std/io")
def test = import("std/test")
def host = import("std/test/host")

export def suite = test.suite("raytracer_golden", fn (s: mut test.Suite): void -> (
    s.test("writes valid PPM to isolated temp dir and matches snapshot", fn io (t: mut test.Context): void -> (
        def dir = host.tempDir(t)  # auto-deleted via t.cleanup(...)
        def outPath = dir + "/scene.ppm"
        def ppmBytes = renderSmallScene()
        io.fs.writeBytes(outPath, ppmBytes)
        t.assertTrue(io.fs.exists(outPath))
        host.assertSnapshot(t, "three_spheres_16x9", ppmBytes)
    ))
))
```

**Snapshot storage & update semantics (`BIP088-D4`):**

- Snapshots live beside the test file at `<testDir>/__snapshots__/<testFileStem>/<sanitizedSnapshotName>.snap` (UTF-8 text) or `.bin` (binary `array of byte`).
- When a snapshot file does not exist yet:
  - With `--update-snapshots` (or in watch mode when approved via the HTML UI): writes the new snapshot and passes.
  - Without `--update-snapshots` (default, and mandatory in `--ci` mode): fails with `kind: "SNAPSHOT_MISSING"` and attaches the actual value so the developer can inspect and approve it explicitly.
- When a snapshot mismatches: fails with `kind: "SNAPSHOT_MISMATCH"`, attaches `{snapshotPath, expected, actual, diff}` (unified line diff for text, offset hex diff + SHA-256/XXH64 checksums via `std/hash` for binary), and surfaces a one-click **"Update Snapshot"** button in the live HTML dashboard.

---

## 5. Static Discovery, Synthetic Harness Generation, Parity & Coverage

### 5.1 File Discovery & Configuration Precedence (`BIP088-D6`)

Given a target root directory (default `.`) or explicit paths:

1. **Test file glob:** Recursively discovers `**/*_test.ba` (configurable via `testIncludes` / `testExcludes`), automatically skipping `target/`, `.git/`, `.m2/`, `node_modules/`, and hidden editor directories.
2. **Configuration discovery & precedence:**
   $$\text{CLI flags} > \texttt{babble-test.json} > \texttt{pom.xml} > \text{built-in defaults}$$
   - `babble-test.json` (optional, parsed via `jackson-jr` with zero extra deps):

     ```json
     {
       "roots": ["src/test/babble", "tests"],
       "searchPaths": ["src/main/babble"],
       "includes": ["**/*_test.ba"],
       "excludes": ["target/**"],
       "modes": ["O1"],
       "parity": false,
       "timeoutMs": 10000,
       "workers": 0,
       "updateSnapshots": false
     }
     ```
   - `pom.xml` static scan (reusing `BIP086-D7`'s fast non-Maven XML scan): automatically picks up `babble-maven-plugin`'s `<sourceDirectory>`, `<testSourceDirectory>`, `<searchPaths>`, and `<excludes>` so existing Maven dogfood projects (`babble-zstd`, `babble-llm`, `examples/doom`, `examples/raytracer`) work with `babble -test --watch` out of the box with **zero** `babble-test.json` file.

### 5.2 Static Export Inspection & Synthetic Harness Generation (`BIP088-D2`)

Because WebAssembly 3.0 (`wasm-js` and `wasm-bare`) has no runtime reflection, test discovery happens **statically at compile time**:

```mermaid
flowchart LR
    Scan["Discover *_test.ba\n(SourceDiscovery)"] --> Parse["Type-check test modules\n(babble-core TypedTree)"]
    Parse --> Inspect["Collect exported bindings\nof type std/test.Suite"]
    Inspect --> Gen["Synthesize ephemeral\n$babble_test_harness.ba"]
    Gen --> ExecJVM["JVM Modes\n(interpret / O0 / O1 / O2\nin CribWorkerPool)"]
    Gen --> ExecWasm["Wasm 3.0 Modes\n(wasm-O1 / wasm-O2\nin WasmExecWorker)"]
    ExecJVM --> Merge["Parity & Report Aggregator\n(CLI / JSON / SSE / JUnit XML)"]
    ExecWasm --> Merge
```

1. `UnitTestDiscovery` type-checks each `*_test.ba` (sharing the compiled module graph across the project) and collects every `export def <name>` whose static type is `std/test.Suite`, recording its exact source file and 1-based line number.
2. A file with zero exported `Suite` bindings produces a clear diagnostic warning (never silent 0-test green!).
3. For each test file (or batch), the runner synthesizes a tiny virtual harness module in memory (`MapModuleSource` layered over `FileModuleSource.rooted(projectRoot)`) that imports the test file, attaches the host runner hooks (external `System.nanoTime()` timing, per-test `stdout`/`stderr` capture, snapshot path resolver, and streaming event callback), and executes the exported suite(s).
4. **Identical execution on JVM and WebAssembly 3.0:** On `wasm-O1`/`wasm-O2`, `WasmCompiler` compiles the exact same synthetic harness module and executes it inside `WasmExecWorker` (Node.js 24 LTS), emitting the exact same structured JSON event lines!

### 5.3 Multi-Mode Execution, Parity & Stack-Trace Hygiene (`BIP088-D5`, `BIP088-D6`)

- **Modes:** `--modes=O1` (default) or any comma-separated combination of `interpret`, `O0`, `O1`, `O2`, `wasm-O1`, `wasm-O2`, `jvm`, `all`.
- **Parity (`--parity`):** When enabled with multiple modes, every test case is verified not only to pass/fail identically across all modes, but also to agree on assertion counts, captured stdout, and failure kind/message (surfacing any optimizer or Wasm divergence as `status: "PARITY_DIVERGENCE"` with a per-mode diff table — directly retiring hand-written multi-mode loops in `babble-zstd` and `babble-llm`).
- **Clean `BIP062` stack traces:** When a test fails or throws an unexpected exception, `BabbleStackTrace` demangles the JVM/Wasm stack frames and strips internal `std/test` / `std/internal/test_*` / `$babble_test_harness` frames so frame `#0` points directly to the user's failing assertion line (`tests/math_test.ba:24`).

### 5.4 Opt-In Coverage Reporting (`--coverage`, `BIP088-D10`)

- **In Maven (`babble:test`):** Supports running inside the active Maven JVM (inheriting `jacoco-maven-plugin`'s `@{jacocoArgLine}`) or passing a configured agent line to worker JVMs, writing standard `target/jacoco-babble.exec` compatible with existing `babble-zstd` coverage gates.
- **In standalone `babble -test --coverage` (and `--watch --coverage`):** Launches JVM workers with the bundled/resolved JaCoCo Java agent (`org.jacoco.agent`), dumps execution data at the end of each run, correlates JVM `babble.<pkg>.<stem>` bytecode counters back to `.ba` source lines via `BIP062` SMAP/`module.debug` tables (excluding `*_test.ba` and `babble.std.*` from the denominator), and attaches a per-file `{linesCovered, linesTotal, branchesCovered, branchesTotal, uncoveredLines[]}` summary to `GET /api/results` and the HTML dashboard's **Coverage** tab.
- Coverage is **off by default** in `--watch` so normal edit-test cycles stay sub-100 ms; users toggle it via `--coverage` or the dashboard toggle.

---

## 6. Live Watch Runner & `babble-crib` Integration (`BIP088-D7`, `BIP088-D8`)

### 6.1 Maven Module Wiring (Zero New Reactor Modules)

On `master`, the 9-module reactor has `babble-crib` depending only on `babble-core`, `babble-backend-jvm`, `babble-backend-wasm`, and `jackson-jr-objects` — with no dependency on `babble-cli` or `babble-maven-plugin`.

`BIP088-D7` places the shared unit test runner, file watcher, and live HTTP/HTML server in `babble-crib` under `org.babblelang.testrunner.*`:

- `babble-crib` stays a standalone JAR (`java -jar babble-crib-1.0-SNAPSHOT.jar --watch <dir>`) **and** acts as a clean library dependency for:
  - `babble-cli` (`babble -test [options] [dir|file...]` and `babble -test --watch [dir]`)
  - `babble-maven-plugin` (`babble:test` goal)
- `babble-runtime` remains strictly `java.base`-only (`RuntimeBoundaryTestCase` untouched), and the reactor stays at 9 modules (`ArchitectureBoundaryTestCase` untouched).

### 6.2 Process & Component Topology

```mermaid
flowchart TB
    Dev["Developer / Editor\n(edits .ba files)"] -->|"Saves file"| FS["Project Directory\n(src/ + tests/)"]
    FS -->|"WatchService\n(100 ms debounce)"| Watch["DirectoryWatcher\n+ ImportGraph"]
    Watch -->|"Prioritized file queue\n(affected first, then rest;\ncancels stale runId)"| Sched["LiveTestScheduler\n(RunStateStore)"]

    subgraph Coord["Coordinator JVM (babble -test --watch / babble-crib --watch) — Never runs user code"]
        Watch
        Sched
        Http["LiveTestHttpServer (jdk.httpserver)\n127.0.0.1:7332 (or unified 7331)"]
        Pool["CribWorkerPool\n(Warm pre-JITted workers + timeout/poison watchdog)"]
        Sched --> Pool
        Sched -->|"SSE broadcast +\nsnapshot update"| Http
        Http -->|"POST /api/rerun\nPOST /api/snapshots/update"| Sched
    end

    Pool -->|"Token-authenticated loopback NDJSON\n(UnitTestRequest -> streaming UnitTestEvent -> UnitTestResponse)"| W1["Warm Worker JVM #1\n(UnitTestEvaluator)"]
    Pool --> W2["Warm Worker JVM #N\n(UnitTestEvaluator)"]
    W1 -.->|"When modes include wasm*"| Node["WasmExecWorker\n(Node.js 24 V8 subprocess)"]

    Browser["Browser Dashboard\n(GET / -> HTML + /app.js + /app.css)"] <-->|"GET /api/events (SSE)\nGET /api/results (JSON)\nPOST /api/rerun"| Http
    Agent["CI / Scripts / AI Agents"] -->|"GET /api/results\nGET /health"| Http
```

### 6.3 `CribProtocol` Extension (Streaming Warm Workers)

`CribProtocol` (`BIP041`) adds a new request/event family alongside existing `.batest.md` `TrialRequest` frames (all numbered with `seq` over the existing token-authenticated loopback socket):

1. **`unitTestRun` (coordinator → worker):**
   `{ "frame": "unitTestRun", "runId": 42, "rootDir": "/abs/path", "testFile": "tests/math_test.ba", "searchPaths": [...], "modes": ["O1"], "parity": false, "filter": "", "tags": [], "excludeTags": [], "seed": 0, "updateSnapshots": false, "timeoutMs": 10000, "coverage": false }`
2. **`unitTestEvent` (worker → coordinator, streamed live as each test finishes):**
   `{ "frame": "unitTestEvent", "runId": 42, "testFile": "tests/math_test.ba", "event": "test-finished", "payload": { ... } }`
3. **`unitTestDone` (worker → coordinator):**
   `{ "frame": "unitTestDone", "runId": 42, "testFile": "tests/math_test.ba", "compileErrors": [...], "summary": {...}, "poisonReason": null, "elapsedMs": 18 }`
4. **Isolation & poison recovery:** Reuses `CribWorkerPool`'s existing per-file watchdog timeout, `System.exit`/OOM/crash kill-and-respawn, and post-run JVM poison audit (system properties, `Locale`, stray threads, Metaspace growth). Unchanged compiler metadata (ANTLR DFA, `BuiltinAxioms`, JIT-compiled `babble-core`) stays hot across runs, keeping warm file re-runs in the **~15–80 ms** range.

### 6.4 Watch Lifecycle, Prioritization & Cancellation (`BIP088-D8`)

```mermaid
sequenceDiagram
    participant Ed as Editor
    participant W as WatchService (100 ms debounce)
    participant S as LiveTestScheduler
    participant P as CribWorkerPool
    participant UI as Browser (SSE)

    Ed->>W: Save math/tables.ba
    W->>S: onFilesChanged(["math/tables.ba"])
    S->>S: Increment runId (N -> N+1); cancel in-flight run N
    S->>S: Query reverse ImportGraph -> affected=[math_test.ba, physics_test.ba], rest=[...]
    S->>UI: SSE event: run-started (runId=N+1, triggeredBy=["math/tables.ba"], totalFiles=9)
    par Dispatch prioritized queue across N warm workers
        S->>P: unitTestRun(math_test.ba) [priority 1]
        S->>P: unitTestRun(physics_test.ba) [priority 1]
    end
    P-->>S: unitTestEvent(test-finished) [~35 ms]
    S-->>UI: SSE event: test-finished (instant live update!)
    S->>P: unitTestRun(remaining 7 files) [priority 2, unless --affected-only]
    P-->>S: unitTestDone (all 9 files complete)
    S-->>UI: SSE event: run-finished (runId=N+1, summary)
```

- **Recursive registration:** Registers every subdirectory under the watched root (excluding ignored directories) and dynamically registers newly created directories on `ENTRY_CREATE`, falling back cleanly on macOS/Linux `OVERFLOW` events by re-scanning mtimes/hashes.
- **Change classification:**
  - `.ba` source change → refreshes that file's outgoing `import(...)` edges, computes transitive reverse-dependent `*_test.ba` files, places them at the front of the queue, and queues all remaining `*_test.ba` files immediately behind (or skips the tail if `--affected-only` is set).
  - Snapshot file change (`__snapshots__/<stem>/*`) → prioritizes `<stem>_test.ba` first, then remaining files.
  - `babble-test.json` / `pom.xml` / non-`.ba` fixture change → reloads config if needed and queues all `*_test.ba` files.
- **Generation cancellation:** If another save arrives while `runId = N` is still executing, the scheduler cancels queued work for `N`, marks in-flight workers stale (discarding late results from `N` and forcibly killing any worker stuck beyond a short grace window), and immediately starts `runId = N + 1`.

### 6.5 Security Boundary (`BIP088-D9`, Extending `BIP041-D5`)

|                                   Endpoint                                   | Methods |            Allowed Clients             |                                                                                                                               Guard                                                                                                                               |
|------------------------------------------------------------------------------|---------|----------------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `GET /`, `GET /app.js`, `GET /app.css`                                       | `GET`   | Local browser                          | Loopback `127.0.0.1` bind (default) + strict `Host` header check (`BIP041-D5`) + strict CSP (`default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:; object-src 'none'; frame-ancestors 'none'`)                                          |
| `GET /api/results` (alias `/results.json`), `GET /api/events`, `GET /health` | `GET`   | Local browser, `curl`, scripts, agents | Strict `Host` check + `Sec-Fetch-Site` must be absent, `none`, or `same-origin` (blocks cross-site browser exfiltration via `fetch`/`EventSource`)                                                                                                                |
| `POST /api/rerun`                                                            | `POST`  | Local dashboard UI or local CLI        | Strict `Host` check + `Sec-Fetch-Site: same-origin` (if present) + per-process 256-bit random `X-Babble-Test-Token` header embedded in `GET /` (`<meta name="babble-test-token">`) — cannot run arbitrary code, only re-runs on-disk tests under the watched root |
| `POST /api/snapshots/update`                                                 | `POST`  | Local dashboard UI                     | Same CSRF/Host/Sec-Fetch-Site guards as `/api/rerun` **plus** strict real-path confinement verifying the target file resolves under `<watchedRoot>/**/__snapshots__/**` and matches an actual mismatching snapshot from the current `runId`                       |
| `POST /crib`, `POST /recycle`                                                | `POST`  | Local CLI / `BIP032` agents only       | **Unchanged from `BIP041-D5`:** unconditionally refuses any request carrying an `Origin` header or non-`none` `Sec-Fetch-Site` with HTTP `403`                                                                                                                    |

---

## 7. HTTP JSON Schema, SSE Events & Live-Refreshed HTML Dashboard

### 7.1 `GET /api/results` (Alias `GET /results.json`) JSON Contract

Returns `200 OK` (`application/json; charset=utf-8`, `Cache-Control: no-store`) with the complete latest run snapshot:

```json
{
  "schemaVersion": 1,
  "runId": 14,
  "state": "idle",
  "rootDir": "/path/to/examples/doom",
  "modes": ["O1"],
  "parity": false,
  "affectedOnly": false,
  "triggeredBy": ["math/tables.ba"],
  "startedAt": "2026-12-24T19:15:02.104Z",
  "finishedAt": "2026-12-24T19:15:02.289Z",
  "durationMs": 185,
  "summary": {
    "files": 9,
    "suites": 11,
    "tests": 64,
    "passed": 62,
    "failed": 1,
    "skipped": 1,
    "errored": 0,
    "timedOut": 0,
    "parityDivergences": 0,
    "assertionsPassed": 418,
    "assertionsFailed": 2
  },
  "compileErrors": [],
  "files": [
    {
      "path": "tests/math_test.ba",
      "priority": "affected",
      "status": "FAILED",
      "durationMs": 28,
      "compileErrors": [],
      "suites": [
        {
          "name": "math",
          "line": 7,
          "status": "FAILED",
          "durationMs": 26,
          "tests": [
            {
              "id": "tests/math_test.ba::math::posMod table[#1]",
              "name": "posMod table[#1]",
              "suitePath": ["math", "posMod table"],
              "file": "tests/math_test.ba",
              "line": 20,
              "tags": [],
              "status": "FAILED",
              "durationMs": 2,
              "assertionsPassed": 0,
              "assertionsFailed": 1,
              "modes": {
                "O1": { "status": "FAILED", "durationMs": 2 }
              },
              "failures": [
                {
                  "kind": "ASSERT_EQ",
                  "message": "posMod(-1, 7)",
                  "expected": "6",
                  "actual": "-1",
                  "diff": "- 6\n+ -1",
                  "snapshotPath": null,
                  "property": null,
                  "stackTrace": [
                    { "file": "tests/math_test.ba", "line": 22, "function": "suite$lambda" }
                  ]
                }
              ],
              "logs": [],
              "stdout": "",
              "stderr": ""
            }
          ]
        }
      ]
    }
  ],
  "coverage": null
}
```

When `--coverage` is enabled, `coverage` populates `{ "linesCovered": ..., "linesTotal": ..., "linePct": ..., "branchesCovered": ..., "branchesTotal": ..., "branchPct": ..., "files": [ { "path": "math/tables.ba", "linePct": 96.4, "branchPct": 88.2, "uncoveredLines": [41, 77] } ] }`.

### 7.2 `GET /api/events` (Server-Sent Events)

Streams `text/event-stream; charset=utf-8` with monotonically numbered event IDs (`id: <runId>:<seq>`) and 15 s `: keepalive` comments:

|    Event Name    |                                                            Payload Summary                                                            |
|------------------|---------------------------------------------------------------------------------------------------------------------------------------|
| `snapshot`       | Sent immediately on connect (or reconnect) with the full `GET /api/results` JSON so the UI hydrates atomically with zero race window. |
| `run-started`    | `{ runId, triggeredBy, modes, prioritizedFiles, totalFiles, startedAt }`                                                              |
| `compile-error`  | `{ runId, file, diagnostics: [ { code, severity, message, renderedPlain, spans } ] }`                                                 |
| `file-started`   | `{ runId, path, priority, workerId }`                                                                                                 |
| `test-finished`  | `{ runId, path, test }` (streams individual passing/failing tests live as they finish)                                                |
| `file-finished`  | `{ runId, path, status, durationMs, summaryDelta }`                                                                                   |
| `run-finished`   | `{ runId, durationMs, summary, coverage }`                                                                                            |
| `watcher-status` | `{ watchedDir, watchedFiles, active, lastError }`                                                                                     |

### 7.3 Self-Contained Live-Refreshed HTML Dashboard (`GET /`)

Served from classpath resources under `babble-crib/src/main/resources/org/babblelang/testrunner/ui/` (`index.html`, `app.js`, `app.css`), strictly offline with zero external fonts, icons, or CDN scripts:

- **Top status bar:** Live SSE connection dot (`Connected` / `Reconnecting...` with automatic fallback polling to `GET /api/results`), animated green/red/amber run indicator, watched directory path, trigger filename(s), `runId`, elapsed ms, active mode badges (`O1`, `wasm-O2`, `parity`), and buttons for **Run All (`a`)**, **Run Failed (`f`)**, and **Toggle Affected-Only**.
- **Summary strip & progress bar:** Total / Passed / Failed / Skipped / Assertions / Duration cards plus live file-completion progress bar while running.
- **Filter bar:** Instant text search (`/`), status filter pills (`All`, `Failed`, `Passed`, `Skipped`), and tag filter pills.
- **Two-pane explorer:**
  - **Left pane:** Collapsible `file → suite → test` tree (affected files badged and sorted to top during watch runs; duration badges per test).
  - **Right detail pane:** Selected test or compile-error inspector showing:
    - Structured **Expected vs Actual diff** (syntax-colored line diff for text/records, aligned offset hex diff for byte arrays/slices, shrunk counterexample + `--seed` copy command for `s.property` failures).
    - **One-click "Update Snapshot" button** on `SNAPSHOT_MISSING` / `SNAPSHOT_MISMATCH` failures (calling `POST /api/snapshots/update`, which immediately updates the snapshot and re-runs the owning test file).
    - Filtered `BIP062` **demangled Babble stack trace** (`file:line` clickable/copyable).
    - **Logs / Stdout / Stderr** tabs and **Modes / Parity** comparison table when multi-mode is active.
    - **Coverage tab** (shown when `--coverage` is enabled) listing per-file line/branch progress bars and uncovered line numbers.
- **Theme & accessibility:** Automatic dark/light theme via `prefers-color-scheme` with manual toggle, keyboard navigation, and zero `innerHTML` injection of untrusted test output (all dynamic strings rendered strictly via `textContent`).

### 7.4 Unified CLI Surface (`babble -test` & `babble-crib --watch`)

```bash
# One-shot test run (fast -O1 default, discovers *_test.ba)
java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar -test [dir|file...]
  [--modes=interpret,O0,O1,O2,wasm-O1,wasm-O2|jvm|all]
  [--parity]
  [--filter=PATTERN]
  [--tag=TAG] [--exclude-tag=TAG]
  [--seed=N]
  [--update-snapshots]
  [--coverage]
  [--workers=N]
  [--timeout=MS]
  [--format=pretty|compact|json|junit]
  [--report-json=path.json] [--report-junit=dir]
  [--ci]                              # forbids missing snapshots & auto-updates
  [-I dir]...

# Live watch runner + JSON endpoint + live HTML dashboard
java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar -test --watch [dir]
  [--host=127.0.0.1] [--port=7332]
  [--affected-only]
  [--debounce=100]
  [--open]                            # prints URL (and optionally opens browser)
  [--modes=...] [--parity] [--coverage]

# Direct unified server invocation via babble-crib (serves /crib + live test runner on one port)
java -jar babble-crib/target/babble-crib-1.0-SNAPSHOT.jar --watch <dir> [--port 7331]
```

Interactive terminal hotkeys while `--watch` is running (matching Vitest): `a` (run all), `f` (re-run failed), `u` (update failing snapshots), `c` (toggle coverage), `q` (quit).

---

## 8. Phased Implementation Plan (`BIP088-P1`–`BIP088-P6`)

|      Phase      |                                                                                                                                                                                                       Deliverables                                                                                                                                                                                                       |                                                                                                                                      Exit Criteria                                                                                                                                       |
|-----------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **`BIP088-P1`** | **Layer-1 `std/test` & Layer-3 `std/test/host`** (`std/test.ba`, `std/internal/test_{assert,gen,runner}.ba`, `std/test/host.ba`): `Suite`, `Context`, `t.assert*`/`t.expect*`, structural/hex/tensor diffs, `s.each`, `s.property` + Hypothesis-style `ChoiceTape` shrinking, `s.parallel` (`BIP043` `threadsafe`), `host.tempDir`, `host.assertSnapshot`, `host.runMain`.                                               | `StdContractTestCase` verifies 15-entry acyclic DAG & Layer-1 `wasm-bare` zero-import compilation; `.batest.md` specs cover `std/test` and `std/test/host` across all 11 engines (`BIP067`) at `>= 90%` line/branch coverage; every `.ba` file `< 1,250` LOC and `-format -check` clean. |
| **`BIP088-P2`** | **Static `*_test.ba` discovery, synthetic harness generator & one-shot `babble -test` CLI**: `UnitTestDiscovery`, `babble-test.json` + `pom.xml` config resolution, synthetic harness emission for JVM and Wasm 3.0, file-level worker parallelism, `--modes` / `--parity`, `BIP062` stack-trace frame filtering, and `pretty`/`compact`/`json`/`junit` reporters.                                                       | End-to-end tests verify discovery, synthetic harness execution across `interpret`, `-O0`, `-O1`, `-O2`, and `wasm-O2`, parity divergence reporting, `assertSnapshot` + `--update-snapshots`, and `--seed` property replay.                                                               |
| **`BIP088-P3`** | **Warm-worker `CribProtocol` streaming & recursive `WatchService` scheduler**: `UnitTestRequest`/`UnitTestEvent`/`UnitTestDone` frames in `babble-crib`, `ImportGraph` reverse-dependency tracker, `DirectoryWatcher` (recursive + dynamic subdir registration + ignore globs + debounce), dependency-prioritized full runs, `--affected-only`, and monotonic `runId` cancellation.                                      | Deterministic integration tests verify sub-100 ms warm re-runs, prioritized affected-first ordering, mid-run cancellation on rapid saves, hang/crash worker kill-and-respawn, and `babble-cli` → `babble-crib` zero-cycle reactor build.                                                 |
| **`BIP088-P4`** | **Live HTTP API (`GET /api/results`, `GET /api/events` SSE, CSRF-guarded `POST /api/rerun` & path-confined `POST /api/snapshots/update`) & strict-CSP HTML dashboard (`GET /`, `/app.js`, `/app.css`)**: wired into `babble -test --watch` and `babble-crib --watch` plus interactive terminal hotkeys.                                                                                                                  | Automated HTTP/SSE & security tests verify JSON schema, SSE streaming/reconnect, CSRF/Host/`Sec-Fetch-Site` enforcement, `__snapshots__` path-traversal rejection, `POST /crib` `Origin` refusal intact, and CSP header compliance.                                                      |
| **`BIP088-P5`** | **Maven `babble:test` goal, opt-in `--coverage` JaCoCo integration & follow-up JUnit Platform `TestEngine`**: (`P5a`) `TestMojo` (`babble:test`) emitting Surefire XML + JSON + Maven JaCoCo exec integration + standalone `--coverage` agent reporting in JSON & HTML; (`P5b`) optional `BabbleTestEngine` SPI for native Surefire/IDE test-tree discovery.                                                             | `babble-maven-plugin` Invoker ITs (`verify.bsh`) pass for JVM, Wasm, and JaCoCo coverage builds; `--coverage` maps `BIP062` SMAP lines cleanly in JSON and HTML.                                                                                                                         |
| **`BIP088-P6`** | **Dogfood migration & `BIP086` schema alignment**: migrate `examples/doom` (retire `tests/harness.ba` runner/assertions and manual `selftest.ba` registration while keeping domain mocks like `RecordingPlatform`), split `examples/raytracer/selftest.ba` into `*_test.ba` suites + snapshot check for `scene.ppm`, migrate `babble-zstd/wasm_selftest.ba` & parity suites, and migrate pure-Babble `babble-llm` tests. | All migrated dogfood projects pass `babble -test`, `babble:test`, and `--watch` cleanly with net boilerplate reduction and byte-identical `examples/raytracer/assets/scene.ppm`.                                                                                                         |
