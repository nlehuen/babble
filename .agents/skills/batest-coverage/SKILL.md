---
name: batest-coverage
description: >-
  Raises Babble's -Pbatest JaCoCo coverage by writing .batest.md specs aimed at
  uncovered lines and branches, checking each draft in milliseconds with
  -crib's BIP041 coverage probes instead of re-running JaCoCo. Use when asked
  to increase, raise or improve batest coverage, close coverage gaps, fix a
  coverage-gate scope below 80%, or cover a given class, method, line or
  branch of src/main through .batest.md specs.
---

# Raising `.batest.md` coverage with `-crib` probes

The `-Pbatest` gate holds seven scopes (`Interpreter (impl.*)`, `Compiler (-O0..-O2)`, `Optimizer (-O1)`, `Optimizer (-O2)`, `Shared Front-End (analysis)`, `Shared Runtime (combined)`, and `Stdlib (std/**/*.ba)`) at `>= 80%` line and branch coverage measured **only from `BatestTestCase` runs of `babble-tests/src/test/batest/**/*.batest.md`** (WebAssembly runs never count), and at `>= 90%` combined with the Java unit-test coverage shard (or the scope's own target or ratcheted branch floor in `babble-tests/src/test/coverage-gate.properties`, `98%` for the Interpreter). This skill raises the `.batest.md` part, the hotspots it ranks are those `.batest.md` leaves uncovered, and every case it lands also raises the combined figure; branches no Babble program can reach belong to Java unit tests built from Java values instead (`babble-tests/src/test/AGENTS.md`). A JaCoCo run takes minutes; a `-crib` trial with probes (`docs/design/04-implemented/bip041_crib-server.md` §9) answers *did this case reach that line, and would the gate credit it ?* in tens of milliseconds. This skill is the loop between the two: find a hotspot, understand it, draft a spec, probe it until credited, land it, and confirm with JaCoCo once per file.

Read `babble-tests/src/test/batest/AGENTS.md` (format, budgets, file layout, review checklist) before writing any case.

## Ground rules

1. **Specs, not coverage hacks.** Every case states behaviour a reviewer can check by reading it: its `stdout` / `error` blocks hold what the language *should* do, reasoned from the code, never output pasted from the crib unchecked. When a mode's output surprises you, or the modes disagree, you found a possible bug: stop, report it (and follow `BIP032`'s jailbreak procedure for a soundness hole) instead of encoding it.
2. **Through Babble source only** (`BIP041-D19`). Never reach `org.babblelang.*` internals through Java interop to hit a line; only the `org.babblelang.tests` fixtures are allowed. `BatestInteropPolicyTestCase` enforces it.
3. **Leave the gate alone.** Don't touch `CoverageScopes`, JaCoCo includes / excludes in `pom.xml`, thresholds, or `BatestCoverageReporter`, and don't add JUnit tests to chase the gate.
4. **Leave `src/main` alone.** A line no Babble program can reach (defensive checks, dead code, paths only the Java API takes) is a finding, not a target: list it in the report as a dead-code or refactoring candidate (see *Dead code* below), don't contort a spec for it, and change production code only if the user asks.
5. **No unreviewed goldens.** Don't add `hir` / `wat` blocks or run `-Dbatest.updateIr=true` unless the case is about lowering and you reviewed the golden.
6. **Budgets hold.** A case under 400 code characters, a preamble under 800, a file under 1,000 lines (`BatestParser`); the crib's `commitReady` tells you.

## Step 1: Baseline

1. Build: `mvn -B -q install -DskipTests` (populates the local repo and builds `babble-crib/target/babble-crib-1.0-SNAPSHOT.jar`).
2. Measure: `mvn -q verify -Pbatest` (minutes; `-Dbatest.minLinePct=0 -Dbatest.minBranchPct=0 -Dbatest.minCombinedLinePct=0 -Dbatest.minCombinedBranchPct=0` keeps a failing gate from hiding the report). It prints the per-scope table and ranked hotspots, and writes `babble-tests/target/batest-report/uncovered.txt` (every missed line and partial branch line, with source text) and `summary.json`. Reuse an existing report only if nothing under `babble-*/src/main` or `babble-tests/src/test/batest` changed since it was written.
3. Record the per-scope table as the baseline for the final report, and note the scopes printing `NEED +N br` / `+N ln`.

A run filtered with `-Dbatest.filter` reports coverage of those files alone: useless for choosing hotspots, useful for confirming one (step 4).

## Step 2: Pick targets

1. Choose the scope: one the user named, else the scopes below the gate, else the lowest.
2. List each scope's classes, ranked by impact: `grep -E '^(# SCOPE|=== #)' babble-tests/target/batest-report/uncovered.txt` (the console summary shows the top 10 per scope). For a class's uncovered methods and lines without re-running tests: `./src/tools/ci_gate.sh --report-only --inspect <Class>` (or directly on host: `mvn -q -pl babble-tests exec:java@batest-report -Pbatest -Dbatest.inspect=<Class> -Dbatest.minLinePct=0 -Dbatest.minBranchPct=0 -Dbatest.minCombinedLinePct=0 -Dbatest.minCombinedBranchPct=0`).
3. Take the probe locations straight from the report: each missed line is listed as `Class:line`, and each line with missed branches as `Class:line:br`, followed by its coverage tag and source text. `grep -E '^ +org\.babblelang\.opt\.HirPurity:' babble-tests/target/batest-report/uncovered.txt` lists a class's lines; `grep -oE 'org\.babblelang\.opt\.HirPurity:[0-9]+(:br)?' babble-tests/target/batest-report/uncovered.txt | head -5` keeps the bare locations.
4. Read the source around each line and work out which Babble program takes that path. Search `babble-tests/src/test/batest` for specs of the same feature: they show the syntax, and the file a new case belongs in.
5. Mind the mode a scope is measured from: `interpret` for the Interpreter, any compiled JVM tier (`-O0`, `-O1`, or `-O2`) for `Compiler (-O0..-O2)`, `-O1` for `Optimizer (-O1)`, the Front-End, and `Stdlib (std/**/*.ba)`, `-O2` for `Optimizer (-O2)`, any JVM mode for the Shared Runtime, never Wasm. A Front-End line reached only in `interpret` counts for nothing; an `Optimizer (-O2)` line reached only at `-O1` neither.
6. Group a few nearby lines (one method, one feature) per draft; skip lines that are unreachable from Babble source (ground rule 4).

## Step 3: Probe loop

Draft outside the suite, for instance `target/coverage-drafts/<feature>.batest.md`, starting from the preamble of the file the case will land in. Then iterate:

```bash
grep -oE 'org\.babblelang\.opt\.HirPurity:[0-9]+(:br)?' babble-tests/target/batest-report/uncovered.txt | head -5 \
    | xargs python3 .agents/skills/batest-coverage/scripts/probe.py --start target/coverage-drafts/purity.batest.md
```

`probe.py` starts a crib if none answers (`--start`), posts the draft with one `probe=` per location across `interpret,O0,O1,O2`, prints the crib's report, and exits `0` once every case passes, every remaining uncovered probe is newly credited (with at least one probe newly credited), and the draft fits its budgets (`1`: not yet; `2`: the crib or the request failed). On existing partial-branch hotspots, pass `--baseline 'babble-tests/src/test/batest/<dir>/**'` (or `'babble-tests/src/test/batest/**'` when cross-suite; cached per probe across trials until `POST /recycle`) so `:br` credit counts strictly over suite-missed arms; omit `--baseline` when probing newly added methods or classes to skip the initial cold baseline scan. For `Stdlib (std/**/*.ba)` targets, paste `babble.std.<mod>.ba:<line>[:br]` directly from `uncovered.txt` and pass `--portable` (`forcePortable=true`) when probing portable implementations shadowed by JVM overlays (e.g. `std/internal/fdlibm_*.ba`, `std/internal/col_tree.ba`). Keep the crib fresh (below): a stale one answers about code you no longer have.

### Keep the crib fresh

A crib answers about the classes its JVMs loaded, not about your working tree, and a stale one doesn't say so: it reports probes as `unreached`, credits lines that moved, or fails a fixture spec as if the language were broken. Three traps:

- **It runs the jar, not `target/classes`.** `mvn compile` or `test-compile` leaves `babble-crib/target/babble-crib-1.0-SNAPSHOT.jar` and `babble-crib/target/lib/*` as they were. After changing production code, run `mvn -B -q install -DskipTests`, then `--recycle`.
- **Workers keep the classes they started with.** `POST /recycle` (`probe.py --recycle`) restarts every worker JVM on the server's class path, so they reload the rebuilt jars and `babble-tests/target/test-classes`: recycle after every rebuild, and after changing a fixture under `babble-tests/src/test/java` (`mvn -q -pl babble-tests test-compile` first). The server JVM itself isn't restarted: its index of class names is built once, so a probe naming a class added since it started (`NewClass.java:120`) fails to resolve, and a change to the crib's own code needs a restart (`pkill -f '[C]ribMain'`, then `--start` — bracket `[C]` so `pkill -f` never signals the parent `bash -c` shell).
- **A crib started with `java -jar` has no test classes.** Specs that import the `org.babblelang.tests` fixtures (`JavaClassDemo`, `ProbeFixture`) then fail with errors such as `Demo.isProxy is not callable`, whatever the draft. `probe.py --start` puts `babble-tests/target/test-classes` and `babble-crib/target/lib/*` on the class path; a crib started by hand needs `java -cp "babble-crib/target/babble-crib-1.0-SNAPSHOT.jar:babble-tests/target/test-classes:babble-crib/target/lib/*" org.babblelang.crib.CribMain`. `--start` reuses any crib that answers on the port, so stop a `-jar` one first.
- **Concurrent worktrees collide on port `7331`.** Check `GET /health`'s `"root"` field before reusing an existing crib. If another worktree already holds `7331`, pass a dedicated port via `--url http://127.0.0.1:<port>` (or `CRIB_URL=http://127.0.0.1:<port>`) with `--start`; `probe.py` refuses to send probes to a crib whose `--root` does not match `pwd`.

When results look wrong, rerun an existing spec of the same feature through the crib: if it fails too, the crib is stale or missing classes, not your draft.

Reading a probe line:

- **`CREDITED`**: the gate will count it once the case lands (with `--baseline`, every suite-missed arm was covered).
- **`ALREADY COVERED`** (`"baselineReached": true`): the baseline suite already covers this line or every arm of this branch; skip it instead of writing a redundant spec.
- **`NOT COVERED`**, reached: the path is taken, but only in modes the scope isn't measured from (step 2.5), or (with `--baseline`) only on arms the suite already covers (`(baseline)`). Shape the input so the crediting mode takes a missed path.
- **`NOT COVERED`**, unreached: the input misses the path. Bisect with probes: add the enclosing method (`Class::method`) and the branch lines leading to the target (`Class:line:br`) to see where execution turns away, then adjust the input. `-Dbabble.dumpIr=hir` on a script shows what the optimizer did to it.
- **`PARTIAL k/n`**: the arms listed as reached are the ones the case took (`next` falls through, `jump` takes the jump, `case k` / `default` for a switch; `@site` tells branches of one line apart; `(baseline)` marks arms the suite already covers when `--baseline` is active). Without `--baseline`, cover every arm until the probe reads `CREDITED`; with `--baseline`, `k/n` counts strictly over suite-missed arms, so both `PARTIAL` and `CREDITED` guarantee a coverage gain.
- **`(static initializer: runs once per worker JVM)`** (`"onceOnly": true` in JSON): a warm worker ran it before your trial, and the suite already credits it to whichever spec ran first; move on.
- **`event budget exhausted`**: a hot branch that keeps taking one arm; its other arms are unseen, not proven missed.
- **`PROBES FAILED`**: the debugger gave up (its reason follows); `--recycle` and retry.
- **Cache-dependent code** (`BytecodeEffectAnalyzer`, `Types`, `JavaClass`, axiom lookups): a warm worker may have filled the cache in an earlier attempt; rerun misses with `--confirm` (`probeConfirm=fresh`).
- **Post-`InlinePass` backend call targets** (`JvmDeadTensorOrigin`, `HirEmitter`, `CallEmitter`): test inside a local `fn` (top-level code runs in `namespaceScope`), keep small callees un-inlined at `-O1`/`-O2` when probing call-site lowering, and use `def _ = f(...)` rather than `discard(f(...))` when builtin arguments are treated as opaque sinks.

Each attempt costs tens of milliseconds: iterate freely, one change at a time. The draft is done when `probe.py` exits `0` and its expectations survive your review.

## Step 4: Land and confirm

1. Move the cases into their feature file (or a new file named after the feature, per `babble-tests/src/test/batest/AGENTS.md`), one property per `##` case, within budgets.
2. Run the file in every mode and the suite-wide checks (single-leg `--mode O1` avoids tripling runtime):

   ```bash
   mvn -q -pl babble-tests test -PO2 -Dspotless.check.skip=true -Dtest=BatestTestCase,WasmBatestTestCase -Dbatest.filter=<dir>/<file>.batest.md
   ./src/tools/ci_gate.sh --skip-build --mode O1 --test FormatterTestCase,ParserGrammarTestCase,BatestInteropPolicyTestCase
   ```
3. Confirm with JaCoCo that the targeted lines are covered, on that file alone:

   ```bash
   mvn -q verify -Pbatest -Dbatest.filter=<dir>/<file>.batest.md -Dbatest.inspect=<Class> \
       -Dbatest.minLinePct=0 -Dbatest.minBranchPct=0 -Dbatest.minCombinedLinePct=0 -Dbatest.minCombinedBranchPct=0
   ```

   The targeted lines must no longer appear as `MISS` (or as `BR` for a branch you covered entirely). A probe and JaCoCo can disagree where JaCoCo filters bytecode (`finally` duplicates, string and enum `switch`es, `assert`): trust JaCoCo, and note the case.

4. Commit each green file with a subject such as `BIP009: cover HirPurity folding guards in compiler/purity.batest.md`, on a branch from fresh `origin/master`. After a session's last file, raise the combined branch floors the new cases earned: `mvn -q verify -Pbatest -Dbatest.updateCoverageFloors=true`, then commit `babble-tests/src/test/coverage-gate.properties` (floors only go up).

## Dead code

Uncovered code nothing can call lowers coverage without being a spec gap. After a `-Pbatest` run, list it:

```bash
python3 .agents/skills/batest-coverage/scripts/dead_code.py
```

The script runs ProGuard `-printusage` over the production module `target/classes` directories (fetching `com.guardsquare:proguard-base` through Maven the first time; the JDK must have `jmods`), crosses the methods it can't reach from Babble's entry points with the JaCoCo aggregate reports, and writes `target/dead-code/inventory.md`: per coverage scope, the unreachable methods with their line and branch counts and the coverage each scope would reach without them, plus those outside the gate.

- Entry points ProGuard can't see are kept by rules derived from `babble-*/src/main`: the `main` methods, the embedding API (`BabbleScriptEngine`'s public and protected members, and everything they reach, such as `HostEffects.Registry` behind `markIO`), the `ServiceLoader` SPIs (`ModuleCompiler`, `JvmScriptBackend`, `AotBackend`, `SelfHostedEngineBackend`), the axiom stubs, and every member or class a string literal names (the JVM bytecode emitters name runtime methods and owners by string, reflection looks members up by name). A method named at run time slips through unless a rule names it, as one does `Faces$SamInvoker.invoke<arity>`: the inventory lists the "unused" methods specs execute anyway, apart, so add a rule for any it shows.
- `tests` marks a method `babble-*/src/test/java` mentions: removing it may need a test change, or it is API kept for tests on purpose. Mark a member kept for tests `@TestOnly` (`org.babblelang.common.TestOnly`): the script keeps it as an entry point, and `ArchitectureBoundaryTestCase` fails if production code calls it, other than from another `@TestOnly` member. A pure helper is better moved to a same-package class under `babble-tests/src/test/java`.
- Code that is statically reachable but that the type checker makes unreachable (paths only a value typed `any` could take) doesn't appear: the probes find it, as lines no Babble program reaches.

Removing dead code changes production code: do it only when the user asks, one scope per pull request, with the full suite and the coverage gate (`./src/tools/ci_gate.sh --full`).

## Step 5: Verify and report

Before finishing or opening a pull request, commit and push `origin/<branch>`, then run the full 7-scope JaCoCo coverage gate to confirm every scope passes and parity holds (`mvn -q verify -Pbatest` or `./src/tools/ci_gate.sh --coverage` on multi-core workstations; on low-CPU hosts with `<= 2` CPUs, verify modified files with the filtered `-Pbatest` check above, then run `./src/tools/ci_gate.sh --coverage`, which auto-dispatches `maven.yml` on the pushed `origin/<branch>`—never defer the coverage gate until after opening the PR). If any scope still misses its threshold or floor, repeat the `-crib` probe loop (plus `./src/tools/ci_gate.sh --coverage-scope <scope> --inspect <Classes>` on multi-core), commit and push `origin/<branch>`, and re-verify; open the PR only once the coverage gate is green and pushed. Report:

- the per-scope line and branch table, before and after;
- the specs added, with the classes and lines each one covers;
- lines left uncovered and why (unreachable from Babble source, needs a feature that doesn't exist yet, JaCoCo-only filter), as candidates for dead-code removal or refactoring;
- any behaviour that looked wrong, with the reproducing `.batest.md`.
