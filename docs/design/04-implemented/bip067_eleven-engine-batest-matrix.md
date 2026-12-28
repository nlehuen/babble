# BIP067: The Eleven-Engine `.batest.md` Matrix

|                |                                                                                                                                                                                                                                                                                                                                                                                                        |
|----------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**        | 067                                                                                                                                                                                                                                                                                                                                                                                                    |
| **Date**       | 2026-12-11                                                                                                                                                                                                                                                                                                                                                                                             |
| **Status**     | Implemented (`BIP067-D1`–`BIP067-D8` settled; `BIP067-I1`–`BIP067-I6` implemented)                                                                                                                                                                                                                                                                                                                     |
| **Depends on** | `.batest.md` v2 and IR goldens ([bip029_batest-v2-and-ir-goldens.md](bip029_batest-v2-and-ir-goldens.md)), Wasm 3.0 backend ([bip025_compile-to-wasm.md](bip025_compile-to-wasm.md)), `babblebabble` ([bip035_babblebabble.md](bip035_babblebabble.md)), Babble Core and Featherweight Babble ([bip046_formal-verification-strategies.md](../03-in-progress/bip046_formal-verification-strategies.md)) |
| **Amends**     | The `.batest.md` format and its runners ([bip029_batest-v2-and-ir-goldens.md](bip029_batest-v2-and-ir-goldens.md)), the `-Pbatest` coverage gate, the CI workflow (`.github/workflows/maven.yml`), and `formal/verify.sh`                                                                                                                                                                              |
| **Scope**      | Run every `.batest.md` case on eleven named execution engines, declare in the specs every case an engine skips, shard each engine across GitHub Actions runners, merge the JaCoCo profiles of every JVM-hosted engine into the seven coverage scopes, and ratchet both coverage and per-engine support (Babble Core, Featherweight).                                                                   |

---

## 1. Motivation

The `.batest.md` corpus (351 files, 6,748 cases) is Babble's specification, and the more independent implementations judge it, the more a passing case means. Today seven engines read it, each in its own way:

|              Engine              |                 Where it runs today                 |                                   How it picks cases                                    |
|----------------------------------|-----------------------------------------------------|-----------------------------------------------------------------------------------------|
| Java interpreter                 | `BatestTestCase`, CI `batest` shards, JaCoCo        | every case                                                                              |
| JVM compiler `-O0`, `-O1`, `-O2` | `BatestTestCase`, CI `batest` shards, JaCoCo        | every case                                                                              |
| Wasm compiler `-O1`, `-O2`       | `WasmBatestTestCase`, CI `batest` shards, no JaCoCo | silently drops session cases, `std/jvm/`, and whatever `WasmPortabilityChecker` rejects |
| Babble Core (Lean)               | `formal/verify.sh`, one unsharded CI job            | silently skips the 85% of cases it cannot judge, held by a `--min-pass` count           |
| Featherweight Babble (Lean)      | `formal/verify.sh --featherweight`                  | reruns the cases Babble Core passes, held by `--min-agree` and `--min-typed`            |

Four engines are missing: the Wasm compiler at `-O0`, and `babblebabble` compiled at `-O2` for the JVM and for Wasm, whose parity runner lives in the standalone `examples/babblebabble/` project with a hard-coded list of skipped directories and cases. A comment such as `;; skip wasm: Java java.util.LinkedList interop` in a spec reads like a declaration but is only a comment.

The result is that nobody can say, for a given case, which engines judged it. A regression that makes an engine skip a case it used to pass goes unnoticed as long as a coarse count still holds.

## 2. Goals

1. **Eleven engines, one corpus.** Every engine of §3 runs every `.batest.md` case (outside `jailbreaks/`) and reports one outcome per case.
2. **Explicit skips.** A case an engine does not judge carries a `skip` declaration naming that engine and a reason. An undeclared skip fails CI, and so does a declared skip the engine no longer needs.
3. **Sharded.** Each engine is split into shards sized to its cost, so the whole matrix fits GitHub Actions' parallelism.
4. **One coverage picture.** Every JVM-hosted engine runs under JaCoCo; a final step merges the profiles and enforces the seven coverage scopes.
5. **Ratchets.** Coverage floors and per-engine support counts (Babble Core passes, Featherweight agreements and well-typed agreements) only go up.

## 3. The engines (`BIP067-D1`)

Engine identifiers are lowercase and stable: they appear in skip declarations, outcome records, artifact names, and ratchet keys.

|          Engine ID           |   Family    |                            Implementation                             |    Host    | JaCoCo |
|------------------------------|-------------|-----------------------------------------------------------------------|------------|--------|
| `interpreter-java-jvm`       | interpreter | `Interpreter` (`babble.mode=interpret`), the reference implementation | JVM        | yes    |
| `interpreter-babble-jvm-o2`  | interpreter | `babblebabble` compiled at `-O2` to JVM bytecode                      | JVM        | yes    |
| `interpreter-babble-wasm-o2` | interpreter | `babblebabble` compiled at `-O2` to Wasm 3.0 (`wasm-js`)              | Node (V8)  | no     |
| `interpreter-lean`           | interpreter | Babble Core, the total Lean 4 reference interpreter                   | native     | no     |
| `verifier-lean`              | verifier    | Featherweight Babble, translated from Babble Core and type-checked    | native     | no     |
| `compiler-jvm-o0`            | compiler    | HIR → JVM bytecode, `-O0`                                             | JVM        | yes    |
| `compiler-jvm-o1`            | compiler    | HIR → JVM bytecode, `-O1`                                             | JVM        | yes    |
| `compiler-jvm-o2`            | compiler    | HIR → JVM bytecode, `-O2`                                             | JVM        | yes    |
| `compiler-wasm-o0`           | compiler    | HIR → Wasm 3.0, `-O0`, run on Node (V8)                               | JVM + Node | yes    |
| `compiler-wasm-o1`           | compiler    | HIR → Wasm 3.0, `-O1`, run on Node (V8)                               | JVM + Node | yes    |
| `compiler-wasm-o2`           | compiler    | HIR → Wasm 3.0, `-O2`, run on Node (V8)                               | JVM + Node | yes    |

The Wasm compilers compile on the JVM, so they run under JaCoCo even though the program runs in Node.

`BatestEngine` (in `org.babblelang.batest`, shared by the runners, `-crib`, and the gate) is the single registry of these identifiers, with three **groups** usable in skip declarations: `wasm` (the three `compiler-wasm-*` engines), `babblebabble` (the two `interpreter-babble-*` engines), and `lean` (`interpreter-lean` and `verifier-lean`).

`verifier-lean` judges a case by comparing Featherweight Babble with Babble Core, so it can only judge cases `interpreter-lean` passes: **a skip of `interpreter-lean` implies a skip of `verifier-lean`**, and needs no separate declaration.

## 4. Declaring skips (`BIP067-D2`)

A case declares its skips in `;; skip` lines at the top of its first input `babble` block (after a `;; babble ...` directive line, if any), one line per reason:

````markdown
## LinkedList iteration through java.util.List

```babble
;; skip wasm, babblebabble: Java java.util.LinkedList interop
;; skip lean: Java interop
def linked: mut java.util.List of int = java.util.LinkedList()
...
```
````

A file declares the skips of all its cases in a `skip` fenced block in its header (before the first `##` case), one declaration per line without the `;; skip` prefix:

````markdown
# Java collections interop

```skip
wasm: JVM-only java.util interop
```
````

- **Placement.** A `;; skip` line applies to its case; only the leading lines of the case's first input block count (a `module=` or `equivalent` block declares nothing). A header `skip` block applies to every case of the file.
- **Syntax.** `<engine-or-group>[, <engine-or-group>...]: <reason>`. The reason is required and kept short (`MAX_REASON`, 120 characters, when blessed). An unknown engine, a duplicate engine within one case, or a file-level and case-level declaration for the same engine fails the parse.
- **Not program text.** Parsers drop a case's leading `;; skip` lines from its program, so adding or removing a declaration never shifts the line numbers its stack traces and diagnostics report.
- **Size.** A declaration is one line, and neither `;; skip` lines nor a header `skip` block count toward a file's 1,000-line budget: the Lean engines alone skip about 5,000 cases, and a four-line block per case would push files past the limit.
- **Every parser honors it.** `BatestV2Parser` (Java) and `BabbleFormal/Core/Batest.lean` both parse the declarations; to every other consumer a `;; skip` line is a Babble comment.

### 4.1 Skip semantics (`BIP067-D3`)

Engines still run declared-skip cases, so that a skip that is no longer needed is noticed. For an engine `E` and a case `c`, the gate compares `E`'s reported status with the declaration:

| `E`'s status on `c` | `skip` declared for `E` |                                          Verdict                                           |
|---------------------|-------------------------|--------------------------------------------------------------------------------------------|
| `pass`              | no                      | ok                                                                                         |
| `pass`              | yes                     | **stale skip**: remove the declaration (the bless step does)                               |
| `fail`              | no                      | **failure**                                                                                |
| `fail`              | yes                     | ok, or **wrong skip reason** if `E` reports another cause (see below)                      |
| `skip`              | no                      | **undeclared skip**: declare it (the bless step does) or make `E` support `c`              |
| `skip`              | yes                     | ok, or **wrong skip reason** as above                                                      |
| missing             | either                  | **unreported case**: an engine that does not report a case fails, whatever the declaration |

`fail` under a declared skip is accepted because an engine's "I cannot run this" is not always distinguishable from a wrong answer (`babblebabble` given a `java.*` import fails at run time). It does not weaken `BIP029-D11`: a known JVM/Wasm divergence on a case Wasm *does* run is still declared with `backend:` outcome blocks, not with a skip.

An accepted failure could hide a new bug behind an old skip, so an engine may also report the `cause` for which it does not pass a case (§5), and the declared reason must then be that cause, alone or followed by `: <detail>`. A file-level declaration joins several reasons with `; `: one of them must match each case, and each must match a case. The two `babblebabble` engines derive the cause of a failure from the outcome:

|               Cause               |                                       Meaning                                       |
|-----------------------------------|-------------------------------------------------------------------------------------|
| `accepts an invalid program`      | the case expects a static error, and the program ran                                |
| `reports a different diagnostic`  | an error or a warning is missing, extra, or worded or placed differently            |
| `rejects a valid program`         | the case expects the program to run, and the portable checker rejects it            |
| `has no tensor runtime`           | the program needs the tensor runtime, which only the Java and compiled engines have |
| `behaves differently at run time` | another output, result or run-time error                                            |
| `hangs`, `crashes the host`       | the case has no outcome                                                             |

The cause of a `skip` is its reason (`uses Java classes`, ...). The Lean engines report no cause, so their reasons are not compared.

A runner may refuse to execute a declared-skip case that would hang or exhaust the host (an engine's stack overflow, an out-of-fuel loop); it then reports `skip` with reason `declared`, and that case is exempt from stale detection. Each runner bounds every case with a timeout, reported as `fail`.

### 4.2 Blessing (`BIP067-D4`)

`-Dbatest.updateSkips=true` on the gate (§6) rewrites the specs from the merged outcomes, as `-Dbatest.updateIr=true` blesses IR goldens: it removes stale declarations, adds a declaration for every undeclared skip (with the engine's reported reason), writes a file-level declaration when every case of a file skips an engine, and fails afterwards so a blessed run never passes CI. Blessing never declares a skip for a `fail`: a failure is fixed, or declared by hand with a reason a reviewer can judge. It only corrects the reason of a skip that is already declared, when the engine reports another cause.

## 5. Outcome records (`BIP067-D5`)

Every engine writes JSON Lines to `outcomes-<engine>-<shard>.jsonl`, one record per case it was assigned:

```json
{"engine":"compiler-wasm-o1","file":"runtime/indexed_list_for_and_compiled_object.batest.md","index":7,"line":69,"name":"LinkedList iteration through java.util.List","status":"skip","reason":"not portable: java.util.LinkedList","durationMs":3.2}
```

`file` is relative to `babble-tests/src/test/batest/`; `index` is the 1-based case index of `BatestV2Parser` (which the Lean parser reproduces); `status` is `pass`, `fail`, or `skip`; `reason` is required for `fail` and `skip`. The optional `cause` says why the engine does not pass the case, in the words a declaration must use (§4.1). The JVM runners keep the fields the coverage reporter already reads (`kind`, `text`, `crash`, `irError`).

Sharding is by case: a case belongs to shard `N` of `M` iff `CRC32(file + "#" + index) % M == N` (`BatestShard`), the same function in Java, in the Lean runner (`--shard N/M`), and in the `babblebabble` Wasm driver.

## 6. The gate (`BIP067-D6`)

`BatestEngineGate` (in `babble-tests`, run by the final CI job and by `ci_gate.sh`) reads every `outcomes-*.jsonl` and the parsed corpus, and fails on:

1. a case some engine did not report (per engine: the shards must partition the corpus exactly once),
2. a failure, an undeclared skip, a stale skip, or a wrong skip reason (§4.1),
3. an engine whose support count drops below its floor in `babble-tests/src/test/engine-support.properties` (§8).

It prints an 11-column matrix summary (pass/fail/skip per engine, top skip reasons) and writes `batest-report/engines.json`.

## 7. CI layout (`BIP067-D7`)

```mermaid
flowchart LR
    build[build] --> batest
    build --> bb
    build --> unitcov[unit-coverage]
    formal[formal: Lean proofs] --> lean
    subgraph batest [batest: 8 shards]
        jvm["interpreter-java-jvm, compiler-jvm-o0/o1/o2<br/>JaCoCo per engine"]
        wasm["compiler-wasm-o0/o1/o2<br/>JaCoCo per engine"]
    end
    subgraph bb [babblebabble-engines: 4 shards]
        bbj["interpreter-babble-jvm-o2 (JaCoCo)"]
        bbw["interpreter-babble-wasm-o2"]
    end
    subgraph lean [formal]
        core["interpreter-lean + verifier-lean"]
    end
    batest --> report[batest-report: JaCoCo merge, coverage gate, engine gate]
    bb --> report
    lean --> report
    unitcov --> report
    report --> ci[CI Gate]
```

- **Shards per job group, not per engine.** Each `batest` shard runs the seven reactor engines of its slice back to back (`-Dbatest.shard=N/8`), and each `babblebabble-engines` shard runs both `babblebabble` engines (`-Dbatest.shard=N/4`). One job per engine would pay the job setup (checkout, JDK, Node and the build's `target/` download) once per engine and shard, about two dozen times per run, while the critical path is `build` then `unit-coverage` (about 3 and 8 minutes): the shards already finish within it. Rebalancing is a change to a `matrix.shard` list and the `N/M` it feeds.
- **Lean.** The `formal` job type-checks the proofs and then runs `babble-core --batest --featherweight --outcomes <file>`, which reports both `interpreter-lean` and `verifier-lean` in under a minute, so it is not sharded (`--shard N/M` exists for when it needs to be).
- **`babblebabble`.** `examples/babblebabble` is a standalone project built from the installed reactor, so its runners stay there: `interpreter-babble-jvm-o2` runs its compiled `-O2` classes under `-Pjacoco`, and `interpreter-babble-wasm-o2` runs `wasm_playground.ba`, compiled to Wasm at `-O2`, in Node 24 (`babblebabble-batest-driver.mjs`). Both reuse `org.babblelang.batest` from `babble-crib` (parser, `BatestShard`, normalization, `BatestOutcomeWriter`), so their records match the other engines'.
- **Final job.** `batest-report` downloads every shard's records and profiles, merges JaCoCo per engine and across engines, runs the coverage report across the reactor with the unit-test profile, and runs `BatestEngineGate`. The `CI Gate` job depends on it.
- **Locally.** `./src/tools/ci_gate.sh` runs the same engines as jobs (`--mode interpret,O0,O1,O2,wasm-O0,wasm-O1,wasm-O2`); `--full` records the Wasm engines' profiles too.

## 8. Coverage and support ratchets (`BIP067-D8`)

**Coverage.** The seven scopes of `CoverageScopes` and their per-engine reports stay: `Interpreter` from `interpreter-java-jvm`, `Compiler` from `compiler-jvm-o0`, `Optimizer (-O1)` from `compiler-jvm-o1`, `Optimizer (-O2)` from `compiler-jvm-o2`, and `Stdlib` from the compiled `std` classes. Every JVM-hosted engine now records a profile: the three Wasm compilers through their own agents (`prepare-agent-compiler-wasm-o0`/`-o1`/`-o2`, sharing the Surefire execution of the JVM compiler at the same level) and `interpreter-babble-jvm-o2` through `examples/babblebabble`'s `jacoco` profile. `merge-all-engines` assembles them with the four JVM engines' profiles into `jacoco-all-engines.exec` (and, with the unit tests, `jacoco-combined-all-engines.exec`), and `BatestCoverageReporter` adds the lines that report covers to the `Shared Front-End` and `Shared Runtime` classes, the code every engine runs, without adding classes to either denominator. The `>= 80%` `.batest.md`-only and `>= 90%` combined targets and the branch floors of `coverage-gate.properties` are unchanged, and the Wasm backend stays excluded until a later BIP adds a scope for it.

**Support.** `babble-tests/src/test/engine-support.properties` holds a floor per engine (`pass.<engine-id>=N`), plus `typed.verifier-lean` (well-typed Featherweight agreements). The gate fails when a count drops below its floor, and `-Dbatest.updateSupportFloors=true` raises the floors to the measured counts. The Babble Core (`--min-pass`), Featherweight (`--min-agree`) and well-typed (`--min-typed`) ratchets moved from `formal/verify.sh` into this file, which `verify.sh` reads, so there is one source of truth.

With explicit skips, every new skip is also visible in review as a diff to a spec, so the floors are a second line of defence rather than the only one.

## 9. Phases

### `BIP067-I1` — Engine registry, skip declarations, outcome records and the gate

- `BatestEngine` registry and groups, and `BatestShard` and a `BatestOutcomeWriter` moved to `babble-crib`'s `org.babblelang.batest` so every runner shares them; skip declaration parsing in `BatestV2Parser` (file and case level) and in the Lean parser (ignored there until `BIP067-I3`).
- `BatestTestCase` and `WasmBatestTestCase` report every case (Wasm session and `std/jvm/` cases become `skip` with a reason instead of being dropped) with the §5 schema, selected by `-Dbatest.engine`.
- `BatestEngineGate` with stale/undeclared/unreported detection, the support-floor file, and `-Dbatest.updateSkips=true` blessing.
- Bless the declarations of the engines CI already runs; the `;; skip wasm:` comments become declarations.

### `BIP067-I2` — `compiler-wasm-o0`

- Lift `WasmBatestTestCase`'s `-O0` exclusion, fix what `-O0` lowering needs on Wasm (or declare it), and add the engine to CI.

### `BIP067-I3` — Lean engines on the matrix

- `babble-core --batest --shard N/M --outcomes <file>` emitting `interpreter-lean` and `verifier-lean` records, honoring skip declarations; bless the Lean declarations; `verify.sh` reads its ratchets from `engine-support.properties`.

### `BIP067-I4` — `babblebabble` engines

- `interpreter-babble-jvm-o2` and `interpreter-babble-wasm-o2` runners in `examples/babblebabble`, replacing `BabbleBabbleParityTestCase`'s hard-coded skip lists with skip declarations.

### `BIP067-I5` — Sharded workflow, JaCoCo merge and ratchets

- Per-engine JaCoCo profiles for the Wasm compilers and `interpreter-babble-jvm-o2`, their merge into `jacoco-all-engines.exec` and its crediting (§8), and `ci_gate.sh` alignment (`wasm-O0`, Wasm profiles under `--full`).

### `BIP067-I6` — Documentation

- `README.md`, `AGENTS.md`, `babble-tests/src/test/AGENTS.md`, `babble-tests/src/test/batest/AGENTS.md` and `docs/ARCHITECTURE.md` describe the eleven engines, skip declarations, the gate and the ratchets.

## 10. Decisions

|       ID        |                                                                                           Decision                                                                                           |
|-----------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **`BIP067-D1`** | Eleven engines with stable lowercase IDs, registered once in `BatestEngine`, with the groups `wasm`, `babblebabble` and `lean`; a skip of `interpreter-lean` implies one of `verifier-lean`. |
| **`BIP067-D2`** | Skips are declared in the specs with a required reason: `;; skip <engines>: <reason>` lines at the top of a case's first input block, or a `skip` fenced block in the file header.           |
| **`BIP067-D3`** | Engines run declared-skip cases; the gate fails on unreported cases, undeclared skips, failures, and stale skips, and accepts a failure under a skip that names the engine's cause.          |
| **`BIP067-D4`** | `-Dbatest.updateSkips=true` blesses declarations mechanically (adding undeclared skips, removing stale ones, never declaring a failure) and fails the run afterwards.                        |
| **`BIP067-D5`** | Every engine writes per-shard JSON Lines outcome records with one schema, and all engines shard by the same `CRC32(file#index)` function.                                                    |
| **`BIP067-D6`** | One gate, `BatestEngineGate`, judges every engine's records against the corpus, the declarations, and the support floors.                                                                    |
| **`BIP067-D7`** | CI shards by job group (8 `batest` shards for the seven reactor engines, 4 `babblebabble` shards, one Lean run), then one final job merges JaCoCo and runs the gate.                         |
| **`BIP067-D8`** | The seven coverage scopes are kept; every JVM-hosted engine's profile is merged and credits the shared front end and runtime; the Lean ratchets join a floor per engine.                     |
