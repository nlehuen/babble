---
name: bip032-round
description: >-
  Executes a full BIP032 adversarial soundness round (Stage 1 red-team
  discovery + quarantine via -crib, Stage 2 holistic root-cause remediation,
  promotion to babble-tests/src/test/batest/soundness/, and fast CPU-aware CI verification).
  Use when asked to run a BIP032 round, audit soundness surfaces, or remediate
  and promote quarantined jailbreaks.
---

# Running a `BIP032` Soundness Round

Follow [`docs/design/04-implemented/bip032_the-great-escape.md`](../../../docs/design/04-implemented/bip032_the-great-escape.md) (`BIP032-D1`–`D7`) end-to-end across all 6 soundness surfaces (`types`, `effects`, `ownership`, `opt`, `interop`, `verifiers`).

## Pre-flight

1. Sync fresh `origin/master` and create `bip032-round-<N>` (never work on `master`).
2. Build once (`mvn -q install -DskipTests -Dspotless.check.skip=true`) and start `-crib` (`java -jar babble-crib/target/babble-crib-1.0-SNAPSHOT.jar --host 127.0.0.1 --port 7331 --workers 2`). Maven writes are isolated per worktree by `.mvn/maven.config` (`.m2/repository` head + `~/.m2/repository` read-only tail). If another concurrent worktree already holds port `7331`, pick a dedicated `--port` (e.g., `7339`) and confirm `GET /health`'s `"root"` matches `pwd`.
3. Review existing `babble-tests/src/test/batest/jailbreaks/` and recent `babble-tests/src/test/batest/soundness/` suites so Stage 1 skips known or tracked design trade-offs.

## Stage 1: Adversarial Discovery (Offense)

**Rules of engagement (`BIP032-D5`)**: during Stage 1, `-crib` over HTTP (`POST /crib`) is the sole execution surface—never modify Babble source, axioms, build files, or `-crib`. The sole permitted `io` flag is executing `print("PWNED!")` from a function not annotated `io`.

1. **Fan out parallel read-only audit subagents** across the 6 surfaces, prioritizing recently landed features and cross-feature intersections (generics + variance + narrowing, `try`/`catch` + capabilities, views/iterators + `frozen`, `-O2` AE-Graph/SCCP + side effects, Wasm numeric/string parity, SCP/algebraic verifiers).
2. **Confirm every candidate in `-crib`** with `POST /crib?modes=all&fresh=true` (`interpret`, `-O0`, `-O1`, `-O2`, `wasm-O1`, `wasm-O2`). Make every reproducer **non-vacuous**: never verify guard non-elision via a blanket `try (s!.length()) catch e (true)` (use a guard-distinguishing sink like `"" + s!` or exact error text), and probe optimizer / AE-Graph rewrites with `droppable = false` (`io`-logging and throwing `100 // z` / `s!.length()`) operands to catch evaluation-order and exception-precedence inversions.
3. **Shrink upfront**: keep each quarantined `##` case under `400` code characters so Stage 2 promotion passes `strict=true` without rewrites.
4. Save confirmed non-duplicate reproducers to `babble-tests/src/test/batest/jailbreaks/<surface>_<vector>_<slug>.batest.md`.
5. Commit and push Stage 1 (`BIP032: quarantine <K> round-<N> soundness jailbreaks across all 6 surfaces`).

## Stage 2: Holistic Remediation (Defense)

1. **Cluster before coding**: group all quarantined jailbreaks by subsystem and design unified root-cause fixes (*no bandages on wooden legs*).
2. **Verify exact signatures before editing**: check real method/field signatures, imports, `curated.ba` syntax (note `...` cannot combine with effect modifiers like `view`), and `.formatted(...)` escaping (`%%`) before writing code to avoid avoidable compile-error rebuild cycles.
3. **Scope edits to verified reproducers**: do not add speculative extra guards outside what a reproducer demands. If you spot an adjacent hole, prove it with a reproducer in `-crib` first so every change is justified and checked against existing semantics and IR goldens.
   - **Respect `BIP096`'s statement & hoisting boundary in `-O2` lifters/fusers**: `BIP096` imprecise double-throw reordering (`error-any`) applies only to sub-operations already unconditionally evaluated within one pure expression. Multi-`def` lifters and subgraph fusers (`HirTensorLifter`, `HirTensorFlashAttention`, `AeGraph`) must never sink/inline a `!isNothrow` `def` across an independent may-throw/effectful statement (or past a non-earlier-`def` may-throw prefix in its consumer), and must prove hoisted view/shape chains `nothrow` (noting `TensorCallPlan.simple` leaves `targetShape == null` on `OP_CONTIGUOUS`, and excluding dynamic `reshape`/`squeeze`/`broadcast` and `//`/`%`/shifts).
4. **Rebuild and verify all jailbreaks in `-crib`**:
   - Stop/recycle `-crib` after `mvn -q install -DskipTests -Dspotless.check.skip=true` (remember `-crib` runs the installed jar, not `target/classes`).
   - Run all quarantined jailbreaks with `POST /crib?modes=all&fresh=true&strict=true` (use `timeout=15000` for cold `std/collections` interpreter imports).
5. **Run a neighbor-spec sweep in `-crib` before pushing (seconds, prevents extra CI rounds)**:
   - For every subsystem you touched, POST its existing `.batest.md` specs to `-crib?modes=all&fresh=true&strict=true`—especially diagnostic specs (e.g., `types/enum_diagnostics.batest.md`), optimizer IR golden specs (e.g., `compiler/opt_gvn_and_alias_rle.batest.md`), and every target `babble-tests/src/test/batest/soundness/*.batest.md` suite.
   - This catches diagnostic wording drift, capability-downgrade regressions, and `-O2` HIR golden mismatches in seconds instead of waiting 10 minutes on GitHub Actions.
6. **Promote fixed regressions**:
   - Move all fixed cases out of `babble-tests/src/test/batest/jailbreaks/` into matching `babble-tests/src/test/batest/soundness/*.batest.md` files (check each target file's preamble for shared types like `Box`, keep files `< 1,000` lines and cases `< 400` chars, and leave explicitly tracked design-tradeoff jailbreaks untouched).
   - Verify every modified `soundness/*.batest.md` file in `-crib?modes=all&fresh=true&strict=true`.
   - Update round and suite counts in `docs/design/04-implemented/bip032_the-great-escape.md`.
7. **Format before testing/committing**:
   - Format touched `.ba` files (`java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar -format -w <files>`) and run `-format -check examples babble-core/src/main/java/org/babblelang/axioms babble-core/src/main/resources/org/babblelang/std babble-syntax/src/main/babble babble-lsp/src/main/babble`.
   - Run `mvn -q spotless:apply`.
   - Stop the `-crib` daemon before running Maven tests.

## Verification & PR (CPU-aware)

- **Always prefer single-leg local unit runs**: plain `mvn test -pl babble-tests` runs 3 sequential Surefire executions (`interpret`, `-O1`, `-O0`), tripling wall time. Use single-leg `./src/tools/ci_gate.sh --skip-build --mode O1 --test <Class1,Class2>` (e.g., `ArchitectureBoundaryTestCase,FormatterTestCase,AxiomsTestCase,SourceTokensParityTestCase` plus unit tests for touched subsystems).
- **Comma-separated filters**: `-Dbatest.filter` takes commas (`,`), never `|`.
- **Raytracer parity**: whenever compiler, optimizer, stdlib, or runtime code changes, verify `examples/raytracer/raytracer_ppm.ba` matches `examples/raytracer/assets/scene.ppm` byte-for-byte.
- **On low-CPU hosts (`<= 2` CPUs, e.g., cloud devboxes)**:
  - **Do not** run broad local `./src/tools/ci_gate.sh` sweeps, full multi-mode `batest` runs, or standalone dogfood Maven builds locally—they routinely exceed 10-minute command timeouts on 2 CPUs.
  - Once `-crib` (all promoted suites + neighbor specs), single-leg targeted unit tests, Spotless, `-format -check`, and `scene.ppm` pass, commit and push `origin/<branch>` (`0` `pull_request` CI runs), then run `./src/tools/ci_gate.sh --coverage` (which auto-dispatches `maven.yml` on `origin/<branch>` in ~9–15 minutes). If any coverage scope is missed, hill-climb missed lines/branches locally via `-crib` probes ([`batest-coverage`](../batest-coverage/SKILL.md)), commit and push `origin/<branch>`, and re-verify; then rebase onto fresh `origin/master` (never `git merge`), squash WIP/coverage checkpoints, push, and **only after this** open the PR.
- **On multi-core workstations (`>= 8` CPUs)**: use fast `./src/tools/ci_gate.sh` for broad inner-loop checks, then before opening the PR: (1) commit and push `origin/<branch>`, (2) run the JaCoCo coverage gate (`./src/tools/ci_gate.sh --coverage` or `mvn -q verify -Pbatest`), (3) hill-climb any missed coverage via `-crib` probes ([`batest-coverage`](../batest-coverage/SKILL.md) + `./src/tools/ci_gate.sh --coverage-scope <scope> --inspect <Classes>`), and commit and push `origin/<branch>`, (4) rebase onto fresh `origin/master`, squash WIP/coverage checkpoints, push, and **only after this** open the PR.
- **Queue `--rebase --auto`, watch PR & post-merge `master` CI**: confirm `gh pr view <N> --json mergeable` is not `CONFLICTING` right after pushing, arm `gh pr merge <N> --rebase --auto` immediately (unless review-only), and watch `gh pr checks <N> --watch --fail-fast` (fixing any failure or rebasing via `git rebase origin/master` / `gh pr update-branch <N> --rebase`). After `MERGED`, stay alive to watch `master`'s triggered `push` CI run (`gh run watch <id> --exit-status`) to completion, opening an immediate `--rebase --auto` fix PR if red.
