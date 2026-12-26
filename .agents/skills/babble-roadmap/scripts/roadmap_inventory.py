#!/usr/bin/env python3
"""Inventory active BIPs against the roadmap in docs/design/README.md (read-only).

Lists every draft, decided and in-progress BIP with its remaining BIP###-P#
phases and the RM### milestones that claim them, then reports where the roadmap
has drifted: phases no milestone claims, milestones whose phases all landed,
milestones missing from one of the README's three views, and stale line counts.

Phase chains and ranges are parsed by src/tools/mark_bip_implemented.py.
"""

from __future__ import annotations

import argparse
import re
import sys
from collections import defaultdict
from dataclasses import dataclass, field
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[4]
sys.dont_write_bytecode = True  # importing below must leave no __pycache__ behind
sys.path.insert(0, str(REPO_ROOT / "src/tools"))

import mark_bip_implemented as phases  # noqa: E402

ACTIVE_FOLDERS = ("01-drafts", "02-decided", "03-in-progress")
RM_RE = re.compile(r"\bRM\d{3}\b")
RM_SECTION_RE = re.compile(r"^### (RM\d{3})\b(.*)$")
RM_ROW_RE = re.compile(r"^\|\s*\*\*\d+\*\*\s*\|\s*\*\*(RM\d{3})\*\*\s*\|")
RM_NODE_RE = re.compile(r'^\s*(RM\d{3})\["([^"]*)"\]')
EDGE_RE = re.compile(r"^\s*(BIP\d{3}) (-->|-\.->\|amends\|) (BIP\d{3})\s*$")
LOC_CLAIM_RE = re.compile(r"`(\w+(?:\.ba)?)` at `([\d,]+)`")

Phase = tuple[str, str]  # (BIP###, token)


@dataclass
class Bip:
    id: str
    folder: str
    title: str
    status: str
    planned: list[Phase]


@dataclass
class Milestone:
    id: str
    views: set[str] = field(default_factory=set)
    planned: set[Phase] = field(default_factory=set)
    landed: set[Phase] = field(default_factory=set)


def phase_key(phase: Phase) -> tuple[str, int, str]:
    number, suffix = phases.parse_phase_token(phase[1])
    return phase[0], number, suffix


def show(items: set[Phase] | list[Phase], letter: str = "P") -> str:
    return ", ".join(f"{b}-{letter}{t}" for b, t in sorted(items, key=phase_key)) or "—"


def collect_phases(text: str) -> tuple[set[Phase], set[Phase]]:
    """Return the (planned, landed) phases named in text, with ranges expanded."""
    found: dict[str, set[Phase]] = {"P": set(), "I": set()}
    pos = 0
    for match in phases.HEAD_RE.finditer(text):
        if match.start() < pos:
            continue
        parsed = phases.parse_chain(text, match.start())
        if parsed is None:
            continue
        items, pos = parsed
        for previous, item in zip([None, *items], items):
            tokens = [item.token]
            if item.is_range and previous is not None and previous.status == item.status:
                tokens = phases.expand_plain_range(previous.token, item.token) or tokens
            found[item.status].update((item.bip, token) for token in tokens)
    return found["P"], found["I"]


def load_bips(design: Path) -> list[Bip]:
    bips = []
    for folder in ACTIVE_FOLDERS:
        for path in sorted((design / folder).glob("bip*.md")):
            text = path.read_text(encoding="utf-8")
            bip_id = "BIP" + path.name[3:6]
            title = re.sub(r"^#\s*BIP\d+:?\s*", "", text.splitlines()[0])
            status = re.search(r"^\|\s*\*\*Status\*\*\s*\|(.*)\|\s*$", text, re.MULTILINE)
            planned, landed = collect_phases(text)
            own = [p for p in planned - landed if p[0] == bip_id]
            bips.append(
                Bip(
                    bip_id,
                    folder,
                    title,
                    status.group(1).strip() if status else "(no Status row)",
                    sorted(own, key=phase_key),
                )
            )
    return bips


def load_milestones(roadmap: str) -> dict[str, Milestone]:
    milestones: dict[str, Milestone] = {}

    def add(rm_id: str, view: str, text: str) -> None:
        milestone = milestones.setdefault(rm_id, Milestone(rm_id))
        milestone.views.add(view)
        planned, landed = collect_phases(text)
        milestone.planned |= planned
        milestone.landed |= landed

    for line in roadmap.splitlines():
        if match := RM_SECTION_RE.match(line):
            add(match.group(1), "section", match.group(2))
        elif match := RM_ROW_RE.match(line):
            add(match.group(1), "table", line.split("|")[4])
        elif match := RM_NODE_RE.match(line):
            # Graph labels abbreviate phase lists, so only their presence is checked.
            add(match.group(1), "graph", "")
    return milestones


def stale_line_counts(root: Path, roadmap: str) -> list[str]:
    claims = {(name, int(count.replace(",", ""))) for name, count in LOC_CLAIM_RE.findall(roadmap)}
    if not claims:
        return []
    actual: dict[str, int] = {}
    for source_dir in root.glob("babble-*/src/main"):
        for path in source_dir.rglob("*"):
            if path.suffix in {".java", ".ba"}:
                name = path.stem if path.suffix == ".java" else path.name
                if any(name == claimed for claimed, _ in claims):
                    with path.open(encoding="utf-8") as source:
                        actual[name] = sum(1 for _ in source)
    return [
        f"`{name}`: roadmap says {count:,} LOC, now "
        + (f"{actual[name]:,}" if name in actual else "not found")
        for name, count in sorted(claims)
        if actual.get(name) != count
    ]


def section(title: str, lines: list[str]) -> None:
    print(f"\n### {title} ({len(lines)})\n")
    print("\n".join(f"- {line}" for line in lines) if lines else "_None._")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--root", type=Path, default=REPO_ROOT, help="repository root")
    root = parser.parse_args().root.resolve()

    design = root / "docs/design"
    readme = (design / "README.md").read_text(encoding="utf-8")
    start = readme.find("\n## Roadmap\n")
    if start < 0:
        raise SystemExit("Error: no '## Roadmap' section in docs/design/README.md")
    roadmap = readme[start:]
    bips = load_bips(design)
    milestones = load_milestones(roadmap)
    claimed_by: dict[Phase, list[str]] = defaultdict(list)
    for milestone in milestones.values():
        for phase in milestone.planned:
            claimed_by[phase].append(milestone.id)

    print("## Active BIPs")
    for folder in ACTIVE_FOLDERS:
        print(f"\n### {folder}")
        for bip in (b for b in bips if b.folder == folder):
            owners = sorted({rm for p in bip.planned for rm in claimed_by[p]})
            print(f"\n- **{bip.id}** {bip.title}")
            print(f"  - Remaining: {show(bip.planned)}")
            print(f"  - Milestones: {', '.join(owners) or 'none'}")
            print(f"  - Status: {bip.status[:400]}")

    print("\n## Open milestones\n")
    for milestone in sorted(milestones.values(), key=lambda m: m.id):
        remaining = milestone.planned - milestone.landed
        print(
            f"- **{milestone.id}**: remaining {show(remaining)};"
            f" landed {show(milestone.landed, 'I')}"
        )
    used = {int(rm[2:]) for rm in RM_RE.findall(readme)}
    print(f"\nNext free milestone number: RM{max(used, default=0) + 1:03d}")

    active = {bip.id for bip in bips}
    print("\n## Dependency edges between active BIPs\n")
    edges = [
        f"- {m.group(1)} {'depends on' if m.group(2) == '-->' else 'amends'} {m.group(3)}"
        for m in map(EDGE_RE.match, readme.splitlines())
        if m and m.group(1) in active and m.group(3) in active
    ]
    print("\n".join(edges) or "_None._")

    print("\n## Roadmap drift")
    section(
        "Planned phases no milestone claims",
        [
            f"{bip.id} ({bip.folder}): {show(missing)}"
            for bip in bips
            if (missing := [p for p in bip.planned if not claimed_by[p]])
        ],
    )
    section(
        "Open milestones whose phases have all landed",
        [m.id for m in milestones.values() if m.landed and not m.planned - m.landed],
    )
    section(
        "Decided or in-progress BIPs with no remaining phase",
        [f"{b.id} ({b.folder})" for b in bips if b.folder != "01-drafts" and not b.planned],
    )
    section(
        "Phases claimed by several milestones",
        [f"{show([p])}: {', '.join(rms)}" for p, rms in claimed_by.items() if len(rms) > 1],
    )
    known = {phase for bip in bips for phase in bip.planned}
    section(
        "Phases a milestone claims but no active BIP still plans",
        [f"{show([p])}: {', '.join(rms)}" for p, rms in claimed_by.items() if rms and p not in known],
    )
    section(
        "Milestones missing from the graph, the summary table or the sections",
        [
            f"{m.id}: no {', '.join(sorted(missing))}"
            for m in milestones.values()
            if (missing := {"graph", "table", "section"} - m.views)
        ],
    )
    section("Stale line counts in the roadmap", stale_line_counts(root, roadmap))
    return 0


if __name__ == "__main__":
    sys.exit(main())
