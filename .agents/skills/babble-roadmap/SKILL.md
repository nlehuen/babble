---
name: babble-roadmap
description: >-
  Decides Babble's next roadmap milestones (RM###) from every draft, decided and
  in-progress BIP plus the architectural debt found by periodic-refactor, then
  updates the Roadmap in docs/design/README.md once the user agrees. Use when
  asked what to build next, to plan, reprioritize or refresh the roadmap, or to
  give newly decided BIPs a milestone.
---

# Deciding the Next Roadmap Milestones

The roadmap is the `## Roadmap` section of [`docs/design/README.md`](../../../docs/design/README.md), whose `## Conventions` govern BIP folders, `BIP###-P#`/`I#`/`Q#`/`D#` identifiers and `RM###` references. Read both before anything else; where this skill and that page disagree, the page wins. The conventions, Git and pull request rules in [`AGENTS.md`](../../../AGENTS.md) apply throughout and are not repeated here.

A session has two parts. Phases 1 to 3 are read-only and end with a proposal. Phase 4 edits the README, and only after the user agrees.

## Phase 1: Take Stock

1. Start from fresh `origin/master`.
2. Run the inventory:

   ```bash
   python3 .agents/skills/babble-roadmap/scripts/roadmap_inventory.py
   ```

   It lists the remaining phases of each BIP in `01-drafts/`, `02-decided/` and `03-in-progress/`, the milestone that claims them, and where the roadmap has drifted. It matches identifiers only, so confirm each finding in the BIP. For example, a phase no milestone claims may be new work, or may have been superseded (`BIP018-P0` by `BIP074`).

3. Read every active BIP, not just its index row: status, open questions, phase table, exit criteria, and "Relationship to Other BIPs". Prerequisites between phases often appear only there (`BIP093-P2` needs `BIP092-P2`, while `BIP093-P1` can start at once).

4. For each BIP note:

   - **Ready phases:** those whose prerequisites have all landed. Check the code or the `BIP###-I#` references when a BIP and the README disagree.
   - **Open questions:** which `BIP###-Q#` block which phase.
   - **Footprint:** the packages and key files the next phase changes.
   - **Holds:** anything the user or the BIP has deferred, and why. Keep it deferred unless the reason no longer applies, and say so if you propose to revive it.
5. Skim the [backlog](../../../docs/design/README.md#backlog-awaiting-a-bip) for items a candidate needs. Such a milestone starts by writing the missing BIP.

## Phase 2: Weigh the Refactoring

Follow **Phase 1 only** of the [`periodic-refactor`](../periodic-refactor/SKILL.md) skill (BIP impact, structural scan, and the BIP × debt matrix), reusing the footprints from above. Its later phases interrogate one design in depth and belong to the session that does the refactoring. In a shallow clone its churn figures are meaningless: run `git fetch --unshallow origin master` first.

For each subsystem in the matrix, choose one outcome:

|               Outcome                |                                                                 When                                                                 |
|--------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------|
| **Its own milestone**                | The debt slows several upcoming BIPs and needs a redesign. The first deliverable is a refactoring BIP (`periodic-refactor` Track A). |
| **First deliverable of a milestone** | One milestone would push a file past the 2,000-LOC hard limit or build on a duplicated seam. A Track B or C pull request goes first. |
| **Nothing now**                      | No upcoming phase touches it. File length alone does not earn a milestone.                                                           |

## Phase 3: Choose and Propose

### Shape the candidates

- A milestone is one coherent delivery that a user or a later BIP can build on, with its own exit criteria. It may take several pull requests, group phases from several BIPs, or take only the first phases of a large BIP.
- Reshape open milestones freely (merge, split, reorder, drop). Never reuse the number of a landed or dropped milestone; the inventory prints the next free one.
- A milestone built on a draft, or on phases with open questions, starts by settling them. List the exact `BIP###-Q#`. It can be next, but do not call it ready.

### Rank them

Rule out candidates with an unmet hard prerequisite or a standing hold. Compare the rest on these points, in this order when they conflict:

1. **Soundness:** closes a known hole or a divergence between engines.
2. **Leverage:** unblocks other BIPs, or makes them smaller. Count the ones it unblocks.
3. **Finishing:** closes a BIP already in progress. Prefer this to opening another one of similar value.
4. **Value:** what a Babble user, or a dogfood project in this repository, can do afterwards.
5. **Cost and risk:** number of layers and engines touched, IR goldens to re-bless, new CI time.

Then check the top candidates against each other. Two milestones may run in parallel only if their footprints do not share a file near the hard limit or change the same representation. A language change goes through every stage listed under "A language change" in `AGENTS.md`, and a grammar change also reaches `docs/GRAMMAR.md`, `babble-syntax` and `formal/`, so avoid scheduling either alongside a rewrite of one of those.

A phase that changes semantics goes before one that ports or mirrors them, so the port is written once: `BIP096-P3` changes how `nothrow` is inferred, and `BIP095-I4` ports that inference to `babble-syntax`.

Ranking is a judgement: give the evidence for it, not a numeric score.

### Present the proposal

Keep it to about a page:

1. **Recommendation:** the one milestone to start next, why now, and its first pull request.
2. **Next milestones** (two to four, in order), as a table: milestone, `BIP###-P#` phases, prerequisites, questions to settle first, refactoring to do first, exit criteria.
3. **Later or on hold:** every other active BIP, one line each with the reason. No active BIP may be missing.
4. **Corrections:** drift to fix in the README whatever the priorities, such as landed milestones still listed as open.
5. **Decisions for the user:** at most three questions whose answer would change the order, each with a recommended answer.

> **STOP GATE:** priorities are the user's call. Do not edit any file until they agree with the order.

## Phase 4: Update the Roadmap

Work on a branch from fresh `origin/master`, and prefix commit subjects as `AGENTS.md` asks. This is a documentation change (`~45s` `docs_only` CI): do not start implementing a milestone in it.

1. Feature PRs intentionally run only `python3 src/tools/bip.py set <PHASE...> implemented` and leave `## Roadmap` / `## Milestones done` untouched so concurrent feature PRs do not collide on `docs/design/README.md`. Harvest every landed milestone surfaced by `roadmap_inventory.py` ("Open milestones whose phases have all landed"), move it from `## Roadmap` to `## Milestones done` in the style of its neighbours, and remove it from the remaining roadmap views. If a landed phase is still written `BIP###-P#`, run `python3 src/tools/bip.py set <PHASE...> implemented` (with `--dry-run` first): it also moves the BIP when its last phase lands. Then correct the wording of its status row and index row.
2. In `docs/design/README.md`, keep every view of the roadmap in step: the opening list of milestones and phases, the sequencing principles, the Mermaid graph (solid arrows for hard prerequisites, dashed for complementary ones), the summary table, and one `### RM###` section per open milestone (**Spans**, **Depends on**, **Decision first** when questions are open, **Deliverables**, **Exit criteria**).
3. Leave volatile figures out of the roadmap (line counts, test counts): they go stale within days, and the scripts report them.
4. Do not name an unimplemented `RM###` outside this README, except in the commit or pull request description that implements it. In BIPs, code and other docs, write `BIP###-P#`.
5. Verify, review the diff, then open the PR and arm `gh pr merge <N> --rebase --auto` (watching `gh pr checks <N> --watch --fail-fast` and `master`'s post-merge `push` CI run):

   ```bash
   python3 .agents/skills/babble-roadmap/scripts/roadmap_inventory.py   # no unexplained drift
   python3 src/tools/bip.py check
   mvn -q spotless:apply && mvn -q spotless:check
   ```
