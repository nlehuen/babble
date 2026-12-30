---
name: periodic-refactor
description: >-
  Guides periodical architectural reviews, BIP-informed subsystem redesigns
  (with interactive user grilling and refactoring BIPs), and structural
  refactorings of Babble's src/main production codebase while protecting
  babble-tests/src/test/batest behavioral specs and the 1,250/2,000-LOC
  thresholds. Use when running a periodic refactor, auditing architectural debt
  against decided/in-progress BIPs, consolidating sprawling subsystems, or
  bringing ceiling-hugging files below threshold.
---

# Periodic Architectural Review & Refactoring

Use this skill for periodical (typically weekly) architectural reviews and structural refactorings of Babble's production source tree under `babble-*/src/main` (`*.java`, `*.ba`; generated sources under `target/` are excluded).

**Core principle:** *Make the upcoming change easy, then make the easy change.* Refactoring sessions start from **decided and in-progress BIPs** and **macro-architectural health** (package sprawl, ceiling-hugging clusters, co-change shotgun surgery, cross-layer duplication, coupling) — never from mechanically slicing the single longest file into sibling helpers.

## Signals & Thresholds (Physical LOC, including comments and blank lines)

Physical line count is a **diagnostic signal** for insufficiently factored code or missing abstractions — not a metric to game.

- **Hard limit — 2,000 LOC**: Enforced automatically by `ArchitectureBoundaryTestCase` across all production source files under `src/main` (`GRANDFATHERED_CEILINGS` is currently empty; if an exemption ever exists, tighten slack `> 50` or delete it once `<= 2,000`).
- **Ceiling-hugging pressure — 1,850–2,000 LOC**: High-priority architectural smell, especially when multiple files in the same subsystem sit near 2,000 LOC (signals features are being wedged around the hard cap via ad-hoc helper shrapnel).
- **Soft limit — 1,250 LOC**: Signal to investigate structural factoring during periodic sessions.
- **Near threshold — 1,100–1,250 LOC**: Flagged for awareness.

## Hard Constraints & Oracle Policy

1. **Behavioral specs in `babble-tests/src/test/batest` (`stdout`/`error` assertions) are 100% immutable across all tracks.** Never weaken, alter, move, or delete behavioral specs.
2. **IR/WAT goldens (`hir`/`wat` blocks under `babble-tests/src/test/batest/compiler/`):**
   - **Track B & Track C (direct refactoring PRs):** Strictly untouched (`git status -- babble-tests/src/test/batest` must be empty; never run `-Dbatest.updateIr=true`).
   - **Track A (architectural redesigns scoped in a refactoring BIP):** Explicitly reviewed `hir`/`wat` golden updates under `compiler/` are permitted *only* when explicitly signed off by the user during Phase 2 grilling, recorded as a `BIP###-D#` decision in the refactoring BIP, and manually diff-reviewed during subsequent implementation (never blind bulk re-blessing).
3. **Anti-Split Litmus Test & No Line-Count Gaming:**
   - **Reject helper-shrapnel splits:** Any proposal whose main effect is moving code from `Foo` into `FooHelper`/`FooSupport`/`FooPart2` with `net src/main LOC >= 0` and an unchanged dependency graph fails the litmus test and must be challenged during grilling unless justified by a genuine, cohesive domain boundary.
   - **No formatting compression:** Never cram code onto long lines, collapse readable multi-line expressions/streams, delete section-separating blank lines, or strip useful comments/Javadoc.
   - Every change must deliver real structural value: deleted duplication, unified representations, simpler invariants, fewer cross-file tangles, or clearer domain boundaries.
4. **Adapt `src/test/java` in lockstep** with structural changes (imports, signatures, reorganizing tests) without weakening assertions or dropping coverage.
5. **Respect Babble invariants:** Read [references/babble-invariants.md](./references/babble-invariants.md) before proposing architectural changes (`ArchitectureBoundaryTestCase`, `RuntimeBoundaryTestCase`, `AxiomsTestCase`, and performance hot paths).

---

## Phase 1: BIP Impact & Architectural Telemetry (System-First)

### 1a. Forward BIP Impact Analysis (Start Here)

Before looking at file lengths, determine which subsystems will carry the heaviest upcoming change load:

1. List remaining planned phases:

   ```bash
   python3 src/tools/bip.py planned
   ```
2. Read all active specifications under `docs/design/02-decided/` and `docs/design/03-in-progress/` (plus the active index and roadmap in `docs/design/README.md`). Skim `docs/design/01-drafts/` for longer-horizon option value so redesigns do not paint future proposals into a corner. Skip `docs/design/06-archived/`.
3. For each active decided and in-progress BIP, map its remaining `BIP###-P#` phases to the **packages, representations (`TypedTree`, `HIR`, `Type`, `AliasHeap`, runtime, backends), and key files** they will modify or extend.

### 1b. Structural Health & Smell Scan

1. Run the file-size and package-rollup audit:

   ```bash
   python3 .agents/skills/periodic-refactor/scripts/audit_file_sizes.py --since "30 days ago"
   ```

   Record baseline **total `src/main` file count**, **total physical LOC**, **ceiling-hugging count (`>= 1,850` LOC)**, and the **Package LOC Rollup**.

2. On the subsystems most impacted by decided/in-progress BIPs (and the heaviest packages in the rollup), run focused `git log` and `rg` probes to surface macro-architectural smells:

   - **Co-change / shotgun-surgery clusters:** Inspect recent commits (`git log -n 60 --name-only --format="---" -- babble-*/src/main`) to spot sets of files that repeatedly change together across features.
   - **Package sprawl & coupling:** Identify flat god-packages (high file count + high total LOC), classes importing many peers, or bloated mutable context/state bags threaded across sibling helpers.
   - **Cross-layer / cross-backend duplication:** Spot repeated dispatch tables, parallel lowering/typing switches, or duplicated translation boilerplate across `TypedTree` / `HIR` / JVM / Wasm / `Interpreter`.
   - **Dead seams:** If `target/dead-code/inventory.md` exists (from `.agents/skills/batest-coverage/scripts/dead_code.py`), note obsolete entry points or dead abstractions left over from earlier migrations.

### 1c. BIP × Architectural Debt Priority Matrix

Synthesize a concise table ranking **3–5 subsystem-level architectural candidates** — intersecting **Forward BIP Impact** (weighting `02-decided/` and imminent `03-in-progress/` phases highest, with `01-drafts/` noted as horizon) against **Structural Debt** (ceiling-hugging clusters, package sprawl, co-change shotgun surgery, and duplication).

---

## Phase 2: Interactive Architectural Grilling

**Do not dump a unilateral execution roadmap.** Interrogate the problem space collaboratively with the user, walking down the decision tree **one focused branch at a time** until every load-bearing architectural decision is resolved.

### Grilling rules

- **Investigate before asking:** If a question can be answered by reading the code, BIPs, or git history, answer it yourself and present the finding — never make the user look up codebase facts.
- **Give a recommended default:** For every design choice you put to the user, state a concrete **(Recommended)** option with brief rationale grounded in BIP impact and codebase evidence. Use `ask_question` when a crisp multi-option fork fits, or concise prose for open architectural trade-offs.
- **Challenge timid defaults:** Actively push back against "carve out a helper class" solutions when the evidence points to a deeper data-model, pass-boundary, or abstraction problem.

### Decision branches to walk through

1. **Target Subsystem & Strategic Leverage:** Confirm which candidate from the BIP × Debt matrix will pay the highest dividend for upcoming work (checking whether any decided/in-progress BIP is paused, reprioritized, or implicitly coupled to another).
2. **Track Selection:** Commit explicitly to one track:
   - **Track A — Architectural Redesign (BIP-First):** Redesign core representations, collapse or re-sequence passes, re-layer sprawling packages, or invert ownership across pipeline boundaries. **Always produces a refactoring BIP** (`docs/design/02-decided/` or `docs/design/01-drafts/`) — no production code edits in this session.
   - **Track B — Subsystem Consolidation (Direct PR):** Eliminate cross-file duplication, replace imperative boilerplate with table-driven or algebraic abstractions, delete obsolete seams, targeting a meaningful **net `src/main` LOC reduction** with `babble-tests/src/test/batest` strictly untouched.
   - **Track C — Tactical Hygiene (Direct PR):** Bounded single-PR cleanup of specific ceiling-hugging files when a fast, low-risk win is explicitly desired (still subject to the Anti-Split Litmus Test).
3. **Deep Inspection & Competing Target Architectures:** Read the chosen subsystem *and* the layers immediately above and below it, then present **2–3 genuinely distinct architectural options** — always including a **bold "if we designed this cleanly today" option** alongside a lower-risk alternative — with:
   - Before/after Mermaid dependency or data-flow diagrams,
   - Expected **file-count** and **net `src/main` LOC** impact,
   - How each option simplifies the specific upcoming `BIP###-P#` phases,
   - Hot-path / performance and invariant trade-offs.
4. **Stress-Test Key Trade-Offs:** Grill the user on the remaining forks before locking the design:
   - Which existing seams or invariants are truly load-bearing vs. historical leftovers?
   - Simplicity vs. performance budget (hot paths vs. cold front-end/analysis code)?
   - For **Track A**: Should explicitly reviewed `hir`/`wat` IR golden updates under `babble-tests/src/test/batest/compiler/` be authorized if the redesigned representation produces cleaner IR, or must IR goldens remain byte-identical too?
   - For **Track A**: Should the BIP land in `docs/design/02-decided/` (all `BIP###-D#` settled during grilling) or `docs/design/01-drafts/` (leaving specific `BIP###-Q#` open), and how should its strangler-fig `BIP###-P#` phases be staged across PRs?

---

## Phase 3: Deliverable Plan & Stop Gate

Only after Phase 2 grilling resolves all open decisions, present the concrete plan for approval:

- **If Track A (Refactoring BIP):**
  - Proposed `BIP###` number (next free number in `docs/design/`), slug, and target folder (`02-decided/` or `01-drafts/`).
  - Settled decisions (`BIP###-D#`), any remaining open questions (`BIP###-Q#`), explicit behavioral-oracle & IR-golden policy, and before/after Mermaid architecture diagram.
  - Staged strangler-fig implementation phases (`BIP###-P1`..`Pk`) where every phase lands green, plus the exact `docs/design/README.md` index row linking the upcoming BIPs it unblocks.
- **If Track B or Track C (Direct Refactoring PR):**
  - Target architecture summary (before/after Mermaid diagram, abstractions merged/deleted, expected per-file and **net `src/main` LOC** impact).
  - Step-by-step incremental commit sequence where every step compiles cleanly and passes both `babble-tests/src/test/batest` (untouched) and `src/test/java` (updated in lockstep).
  - Affected `src/test/java` test classes and high-risk areas (ordering dependencies, reflection/bytecode assumptions, boundary tests, hot paths).

> **STOP GATE:** Stop after presenting Phase 3 for final sign-off. **Do not edit any files** until the user explicitly approves the deliverable plan.

---

## Phase 4: Execution & Verification (Only After User Approval)

Ensure all work happens on a dedicated branch created from fresh `origin/master` (never directly on `master`).

### Track A Execution: Author & Validate the Refactoring BIP

1. Write `docs/design/<01-drafts|02-decided>/bipNNN_<slug>.md` following Babble BIP conventions (`BIP###-D#`, `BIP###-Q#`, `BIP###-P#`, Mermaid diagrams, problem telemetry, before/after architecture, oracle/IR-golden policy, strangler-fig phase table, and explicit mapping to the decided/in-progress BIPs it unblocks).
2. Update `docs/design/README.md` (BIP index table; remember never to mention unimplemented `RM###` identifiers outside `docs/design/README.md`).
3. Verify BIP integrity and formatting:

   ```bash
   python3 src/tools/bip.py check
   mvn -q spotless:apply && mvn -q spotless:check
   ```
4. Commit the BIP on the branch and stop — implementation proceeds in dedicated follow-up sessions executing `BIP###-P1`..`Pk`.

### Track B / Track C Execution: Incremental Refactoring PR

1. Execute the approved roadmap one green step at a time:
   - After each step, rebuild (`mvn -q install -DskipTests -Dspotless.check.skip=true`), recycle `-crib` (`POST /recycle`) if running, and sweep neighbor `.batest.md` specs across all modes (`POST /crib?modes=all&fresh=true&strict=true`).
   - Run single-leg boundary and affected JUnit checks:

     ```bash
     ./src/tools/ci_gate.sh --skip-build --mode O1 --test ArchitectureBoundaryTestCase,RuntimeBoundaryTestCase,<TargetedTest>
     ```
   - Verify `git status -- babble-tests/src/test/batest` is completely empty.
   - Run `mvn -q spotless:apply`, check `python3 .agents/skills/periodic-refactor/scripts/audit_file_sizes.py --check-hard-limit`, and review your diff to confirm reductions came from genuine factoring (not stripped comments/blank lines or helper shrapnel).
   - Commit each green step with a concise English-punctuated message (e.g., `Refactor: unify HirSccpPass and HirSccpBounds transfer table`).
2. Run the CPU-aware final verification ladder (details in [references/babble-invariants.md](./references/babble-invariants.md)):
   - `python3 .agents/skills/periodic-refactor/scripts/audit_file_sizes.py --check-hard-limit` and report before/after **file count**, per-file LOC, and **net `src/main` LOC**.
   - `git status -- babble-tests/src/test/batest` (must be empty).
   - If classes/files moved across packages, update relative Markdown links in `docs/` and run `./src/tools/ci_gate.sh --skip-build --mode O1 --test OptimizationZooTestCase`.
   - `mvn -q spotless:check` (plus `mvn -q -f <project>/pom.xml spotless:apply` on touched standalone POMs such as `babble-zstd/pom.xml` or `babble-llm/pom.xml`) and repository `.ba` formatter check (`java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar -format -check examples babble-core/src/main/java/org/babblelang/axioms babble-core/src/main/resources/org/babblelang/std babble-syntax/src/main/babble babble-lsp/src/main/babble`).
   - If compiler/IR/runtime hot paths were touched, verify `examples/raytracer/raytracer_ppm.ba` matches `examples/raytracer/assets/scene.ppm` byte-for-byte (and spot-check `org.babblelang.bench.Benchmarks` if hot-loop structure changed).
   - **Multi-core workstations (`>= 8` CPUs):** commit and push `origin/<branch>`, then run the JaCoCo coverage gate (`./src/tools/ci_gate.sh --coverage --protect-batest`, or `./src/tools/ci_gate.sh --protect-batest` + `mvn -q verify -Pbatest`, plus `--argon`/`--dogfood` if touched) before opening the PR.
   - **Low-CPU hosts (`<= 2` CPUs):** skip broad local sweeps once `-crib`, single-leg unit/boundary tests, Spotless, `-format -check`, and `scene.ppm` pass; instead commit and push `origin/<branch>` and run `./src/tools/ci_gate.sh --coverage --protect-batest` (which auto-dispatches `maven.yml` on `origin/<branch>`) before opening the PR.
   - **Pre-PR coverage hill-climb, squash & auto-merge:** if the pre-PR JaCoCo gate flags a coverage drop, close it before opening the PR (with Java-value unit tests under `src/test/java` when `.batest.md` is frozen on Track B/C, or `-crib` probes via [`batest-coverage`](../batest-coverage/SKILL.md) + `--coverage-scope <scope> --inspect <Classes>` when `.batest.md` is not frozen) and commit and push `origin/<branch>`. Once the coverage gate passes, rebase onto fresh `origin/master` (never `git merge`), squash WIP/coverage checkpoints into 1 (or a few clean phase) commit(s), run `python3 src/tools/bip.py set <PHASE...> implemented` only when completing a BIP phase (leave `## Roadmap` / `## Milestones done` untouched for `/babble-roadmap`), push, and **only after this** open the PR. Verify `gh pr view <N> --json mergeable` is not `CONFLICTING`, arm `gh pr merge <N> --rebase --auto` (unless review-only), watch `gh pr checks <N> --watch --fail-fast`, and after `MERGED` watch `master`'s `push` CI run (`gh run watch <id> --exit-status`) to completion—opening an immediate `--rebase --auto` fix PR if red.
