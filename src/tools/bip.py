#!/usr/bin/env python3
"""Manage the state of Babble Improvement Proposals (BIPs) and of their phases.

Commands:
  set      Change the state of whole BIPs or of single phases, and everything that follows
           from it: phase references across the repository (BIP###-P# to BIP###-I#), the
           lifecycle folder, links, status labels, and docs/design/README.md (index row,
           Mermaid class and click target).
  planned  List the BIP###-P# references that remain.
  check    Verify the rules below.

States, and what each requires:
  state        folder           Mermaid class  status label           phases
  draft        01-drafts/       draft          Draft                  none implemented
  decided      02-decided/      decided        Decided                planned only, at least one
  in-progress  03-in-progress/  partial        Partially implemented  at least one planned
  implemented  04-implemented/  implemented    Implemented            none planned
  reference    05-reference/    reference      Active                 any
  archived     06-archived/     archived       any, but an Archived   any
                                               banner is required

No phase may be written both BIP###-P# and BIP###-I#. Archived BIPs are exempt.

`set` works out the whole change in memory and refuses to write any of it unless `check`
would pass afterwards. A phase can only be set to implemented; its BIP then becomes
in-progress, or implemented when no planned phase remains. Setting a whole BIP to
implemented also promotes all its remaining phases.

Examples:
  python3 src/tools/bip.py set --dry-run --diff BIP026-P2..P3 implemented
  python3 src/tools/bip.py set BIP071-P5 implemented
  python3 src/tools/bip.py set BIP102 decided
  python3 src/tools/bip.py planned
  python3 src/tools/bip.py check
"""

from __future__ import annotations

import argparse
import collections
import difflib
import os
import posixpath
import re
import shutil
import subprocess
import sys
from collections.abc import Iterator
from dataclasses import dataclass
from pathlib import Path

IGNORED_DIRS = {
    *(".git", ".claude", ".m2", "target"),
    *("__pycache__", ".idea", ".vscode", "node_modules"),
}
DESIGN = "docs/design"
README = f"{DESIGN}/README.md"
ARCHIVED = "06-archived"

# --- Repository files ---------------------------------------------------------


def find_repo_root(explicit_root: str | None) -> Path:
    if explicit_root:
        return Path(explicit_root).resolve()
    try:
        out = subprocess.check_output(
            ["git", "rev-parse", "--show-toplevel"],
            stderr=subprocess.DEVNULL,
            text=True,
        ).strip()
        if out:
            return Path(out).resolve()
    except (subprocess.CalledProcessError, FileNotFoundError):
        pass
    # Fallback: two parents above src/tools/bip.py.
    return Path(__file__).resolve().parents[2]


def iter_repo_files(root: Path) -> list[Path]:
    """Return the repository's files, tracked or not yet added, but never ignored ones.

    Asking git keeps other worktrees nested under the root (.claude/worktrees/) out of reach.
    Outside a git repository, walk the tree instead.
    """
    try:
        out = subprocess.check_output(
            [
                *("git", "-C", str(root), "ls-files", "-z"),
                *("--cached", "--others", "--exclude-standard"),
            ],
            stderr=subprocess.DEVNULL,
        )
    except (subprocess.CalledProcessError, FileNotFoundError):
        files: list[Path] = []
        for dirpath, dirnames, filenames in os.walk(root):
            dirnames[:] = sorted(d for d in dirnames if d not in IGNORED_DIRS)
            files.extend(Path(dirpath) / fn for fn in sorted(filenames))
    else:
        # A set, because git lists a file with merge conflicts once per stage.
        names = {os.fsdecode(entry) for entry in out.split(b"\0") if entry}
        files = [root / name for name in sorted(names)]
    return [p for p in files if p.is_file()]


def read_text_file(path: Path) -> str | None:
    try:
        raw = path.read_bytes()
    except OSError:
        return None
    if b"\0" in raw:
        return None
    try:
        return raw.decode("utf-8")
    except UnicodeDecodeError:
        return None


class Tree:
    """The repository's files, with edits and moves held in memory until apply()."""

    def __init__(self, root: Path) -> None:
        self.root = root
        self.names = {p.relative_to(root).as_posix() for p in iter_repo_files(root)}
        self.edits: dict[str, str] = {}
        self.moves: dict[str, str] = {}  # new name -> name on disk
        self._disk: dict[str, str | None] = {}

    def original(self, name: str) -> str | None:
        """Return the text on disk of a file given by its current name (None if binary)."""
        name = self.moves.get(name, name)
        if name not in self._disk:
            self._disk[name] = read_text_file(self.root / name)
        return self._disk[name]

    def read(self, name: str) -> str | None:
        return self.edits[name] if name in self.edits else self.original(name)

    def write(self, name: str, text: str) -> None:
        self.names.add(name)
        self.edits[name] = text

    def move(self, old: str, new: str) -> None:
        self.names.remove(old)
        self.names.add(new)
        self.moves[new] = self.moves.pop(old, old)
        if old in self.edits:
            self.edits[new] = self.edits.pop(old)

    def texts(self, *suffixes: str) -> Iterator[tuple[str, str]]:
        for name in sorted(self.names):
            if not suffixes or name.endswith(suffixes):
                text = self.read(name)
                if text is not None:
                    yield name, text

    def live_texts(self) -> Iterator[tuple[str, str]]:
        """Yield the files whose phase references count: no archived BIPs, nor this tool."""
        for name, text in self.texts():
            if "BIP" in text and not name.startswith(
                (f"{DESIGN}/{ARCHIVED}/", "src/tools/bip.py", "src/tools/test_bip.py")
            ):
                yield name, text

    def changed(self) -> list[str]:
        edited = {name for name, text in self.edits.items() if text != self.original(name)}
        return sorted(edited | {new for new, old in self.moves.items() if new != old})

    def apply(self) -> None:
        for new, old in self.moves.items():
            if new == old:
                continue
            (self.root / new).parent.mkdir(parents=True, exist_ok=True)
            git_mv = ["git", "-C", str(self.root), "mv", old, new]
            try:
                subprocess.run(git_mv, check=True, capture_output=True)
            except (subprocess.CalledProcessError, FileNotFoundError):
                shutil.move(self.root / old, self.root / new)  # not tracked by git
        for name, text in self.edits.items():
            path = self.root / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(text.encode("utf-8"))


# --- Phase references ---------------------------------------------------------

# Phase token: digits with optional single lowercase letter suffix (e.g. 0, 0a, 6b, 12).
PHASE_TOKEN_RE = re.compile(r"^(\d+)([a-z]?)$")

# CLI spec:
#   BIP021-P4
#   BIP008-P6a
#   BIP021-P4..P6 / BIP021-P4-P6 / BIP021-P4–P6
#   BIP021-P4..BIP021-P6 / BIP021-P4-BIP021-P6 / BIP021-P4–BIP021-P6
CLI_SINGLE_RE = re.compile(r"^(BIP\d{3,})-P(\d+[a-z]?)$", re.IGNORECASE)
CLI_RANGE_RE = re.compile(
    r"^(BIP\d{3,})-P(\d+[a-z]?)(?:\.\.|-|–|—)(?:(BIP\d{3,})-)?P(\d+[a-z]?)$",
    re.IGNORECASE,
)

# Head of a reference chain in text: optional balanced backticks around BIP###-[PI]<tok>.
HEAD_RE = re.compile(
    r"(?<![A-Za-z0-9_])(?:`(BIP\d{3,})-([PI])(\d+[a-z]?)`|(BIP\d{3,})-([PI])(\d+[a-z]?))(?![A-Za-z0-9_])"
)

# Continuation of a chain (matched at pos via Pattern.match, so no leading ^):
#   1) Range dash (–, —, -) followed by optional BIP###- and [PI]<tok>
#   2) List separator (,, /, &) followed by UNPREFIXED [PI]<tok>
CONT_RANGE_RE = re.compile(
    r"(\s*[–—-]\s*)(?:`(?:(BIP\d{3,})-)?([PI])(\d+[a-z]?)`|(?:(BIP\d{3,})-)?([PI])(\d+[a-z]?))(?![A-Za-z0-9_])"
)
CONT_LIST_RE = re.compile(
    r"(\s*[,/&]\s*)(?:`([PI])(\d+[a-z]?)`|([PI])(\d+[a-z]?))(?![A-Za-z0-9_])"
)

# A bare P# left behind by a promotion, for hints only.
BARE_PHASE_RE = re.compile(r"(?<![A-Za-z0-9_-])P(\d+[a-z]?)(?![A-Za-z0-9_])")

Phase = tuple[str, str]  # (BIP###, token)


@dataclass
class ChainItem:
    bip: str
    status: str  # "P" or "I"
    token: str   # e.g. "0", "6a"
    prefixed: bool
    backticked: bool
    sep_before: str  # "" for head, else raw separator before this item
    is_range: bool   # True if sep_before is a range dash linking previous item to this one


def parse_phase_token(tok: str) -> tuple[int, str]:
    m = PHASE_TOKEN_RE.match(tok)
    if not m:
        raise ValueError(f"Invalid phase token: {tok}")
    return int(m.group(1)), m.group(2)


def parse_cli_spec(spec: str) -> list[tuple[str, str]]:
    """Expand a CLI phase specification into [(BIP###, token), ...]."""
    m = CLI_SINGLE_RE.match(spec)
    if m:
        return [(m.group(1).upper(), m.group(2).lower())]

    m = CLI_RANGE_RE.match(spec)
    if m:
        bip = m.group(1).upper()
        end_bip = m.group(3).upper() if m.group(3) else bip
        if end_bip != bip:
            raise ValueError(f"Range endpoints must share the same BIP: {spec}")
        start_num, start_suf = parse_phase_token(m.group(2).lower())
        end_num, end_suf = parse_phase_token(m.group(4).lower())
        if not start_suf and not end_suf:
            if start_num > end_num:
                raise ValueError(f"Range start exceeds end: {spec}")
            return [(bip, str(n)) for n in range(start_num, end_num + 1)]
        if start_num == end_num and start_suf and end_suf and start_suf <= end_suf:
            return [
                (bip, f"{start_num}{chr(c)}")
                for c in range(ord(start_suf), ord(end_suf) + 1)
            ]
        raise ValueError(
            f"Cannot expand mixed sub-phase range '{spec}': list sub-phases explicitly"
        )

    raise ValueError(
        f"Invalid phase specification '{spec}' "
        "(expected BIP###-P#, e.g. BIP021-P4 or BIP021-P4..P6)"
    )


def format_token(
    bip: str,
    status: str,
    token: str,
    prefixed: bool,
    backticked: bool,
) -> str:
    text = f"{bip}-{status}{token}" if prefixed else f"{status}{token}"
    return f"`{text}`" if backticked else text


def expand_plain_range(start_tok: str, end_tok: str) -> list[str] | None:
    s_num, s_suf = parse_phase_token(start_tok)
    e_num, e_suf = parse_phase_token(end_tok)
    if not s_suf and not e_suf and s_num <= e_num:
        return [str(n) for n in range(s_num, e_num + 1)]
    if s_num == e_num and s_suf and e_suf and s_suf <= e_suf:
        return [f"{s_num}{chr(c)}" for c in range(ord(s_suf), ord(e_suf) + 1)]
    return None


def rewrite_range(
    start: ChainItem,
    end: ChainItem,
    targets: set[tuple[str, str]],
    warnings: list[str],
    context: str,
    prefix_if_planned: bool = False,
) -> tuple[str, bool, bool]:
    """Rewrite a range `start–end`.

    Returns (rendered, any_changed, ends_with_planned).
    """
    bip = start.bip
    dash = end.sep_before

    # Only planned ranges can be promoted.
    if start.status != "P" or end.status != "P":
        raw = (
            format_token(bip, start.status, start.token, start.prefixed, start.backticked)
            + dash
            + format_token(bip, end.status, end.token, end.prefixed, end.backticked)
        )
        return raw, False, (end.status == "P")

    start_prefixed_if_planned = start.prefixed or prefix_if_planned

    expanded = expand_plain_range(start.token, end.token)
    if expanded is not None:
        statuses = ["I" if (bip, tok) in targets else "P" for tok in expanded]
        if all(s == "P" for s in statuses):
            raw = (
                format_token(bip, "P", start.token, start_prefixed_if_planned, start.backticked)
                + dash
                + format_token(bip, "P", end.token, end.prefixed, end.backticked)
            )
            return raw, (start_prefixed_if_planned != start.prefixed), True
        if all(s == "I" for s in statuses):
            out = (
                format_token(bip, "I", start.token, start.prefixed, start.backticked)
                + dash
                + format_token(bip, "I", end.token, end.prefixed, end.backticked)
            )
            return out, True, False

        # Partial range: split into contiguous runs of I and P.
        runs: list[tuple[str, str, str]] = []
        run_status = statuses[0]
        run_start = expanded[0]
        run_end = expanded[0]
        for tok, st in zip(expanded[1:], statuses[1:]):
            if st == run_status:
                run_end = tok
            else:
                runs.append((run_status, run_start, run_end))
                run_status = st
                run_start = tok
                run_end = tok
        runs.append((run_status, run_start, run_end))

        parts: list[str] = []
        for idx, (st, r_start, r_end) in enumerate(runs):
            if idx > 0:
                head_prefixed = True
            else:
                head_prefixed = start_prefixed_if_planned if st == "P" else start.prefixed
            if r_start == r_end:
                parts.append(format_token(bip, st, r_start, head_prefixed, start.backticked))
            else:
                parts.append(
                    format_token(bip, st, r_start, head_prefixed, start.backticked)
                    + dash
                    + format_token(bip, st, r_end, end.prefixed, end.backticked)
                )
        return ", ".join(parts), True, (runs[-1][0] == "P")

    # Mixed sub-phase range (e.g. BIP008-P5–BIP008-P6b or P0b–BIP001-P3).
    s_num, _ = parse_phase_token(start.token)
    e_num, _ = parse_phase_token(end.token)
    start_hit = (bip, start.token) in targets
    end_hit = (bip, end.token) in targets
    middle_nums = list(range(s_num + 1, e_num))
    # Consider an intermediate integer covered if either itself or any sub-phase of it is targeted.
    bip_targets = {tok for b, tok in targets if b == bip}
    middle_hits = [
        str(k) in bip_targets or any(t.startswith(f"{k}") and len(t) > len(str(k)) for t in bip_targets)
        for k in middle_nums
    ]
    if start_hit and end_hit and all(middle_hits):
        out = (
            format_token(bip, "I", start.token, start.prefixed, start.backticked)
            + dash
            + format_token(bip, "I", end.token, end.prefixed, end.backticked)
        )
        return out, True, False
    if not start_hit and not end_hit and not any(middle_hits):
        raw = (
            format_token(bip, "P", start.token, start_prefixed_if_planned, start.backticked)
            + dash
            + format_token(bip, "P", end.token, end.prefixed, end.backticked)
        )
        return raw, (start_prefixed_if_planned != start.prefixed), True

    warnings.append(
        f"{context}: partial match on sub-phase range "
        f"{bip}-P{start.token}{dash.strip()}P{end.token} — please update manually"
    )
    raw = (
        format_token(bip, "P", start.token, start_prefixed_if_planned, start.backticked)
        + dash
        + format_token(bip, "P", end.token, end.prefixed, end.backticked)
    )
    return raw, (start_prefixed_if_planned != start.prefixed), True


def parse_chain(text: str, start_pos: int) -> tuple[list[ChainItem], int] | None:
    m = HEAD_RE.match(text, start_pos)
    if not m:
        return None
    if m.group(1) is not None:
        bip, status, token, backticked = m.group(1), m.group(2), m.group(3), True
    else:
        bip, status, token, backticked = m.group(4), m.group(5), m.group(6), False

    items = [
        ChainItem(
            bip=bip,
            status=status,
            token=token,
            prefixed=True,
            backticked=backticked,
            sep_before="",
            is_range=False,
        )
    ]
    pos = m.end()

    while pos < len(text):
        rm = CONT_RANGE_RE.match(text, pos)
        if rm:
            sep = rm.group(1)
            if rm.group(3) is not None:
                c_bip, c_status, c_tok, c_bt = rm.group(2), rm.group(3), rm.group(4), True
            else:
                c_bip, c_status, c_tok, c_bt = rm.group(5), rm.group(6), rm.group(7), False
            if c_bip is not None and c_bip != bip:
                break
            items.append(
                ChainItem(
                    bip=bip,
                    status=c_status,
                    token=c_tok,
                    prefixed=(c_bip is not None),
                    backticked=c_bt,
                    sep_before=sep,
                    is_range=True,
                )
            )
            pos = rm.end()
            continue

        lm = CONT_LIST_RE.match(text, pos)
        if lm:
            sep = lm.group(1)
            if lm.group(2) is not None:
                c_status, c_tok, c_bt = lm.group(2), lm.group(3), True
            else:
                c_status, c_tok, c_bt = lm.group(4), lm.group(5), False
            items.append(
                ChainItem(
                    bip=bip,
                    status=c_status,
                    token=c_tok,
                    prefixed=False,
                    backticked=c_bt,
                    sep_before=sep,
                    is_range=False,
                )
            )
            pos = lm.end()
            continue

        break

    return items, pos


def rewrite_chain(
    items: list[ChainItem],
    targets: set[tuple[str, str]],
    warnings: list[str],
    context: str,
) -> tuple[str, bool]:
    """Rewrite a parsed BIP phase chain. Returns (new_text, changed)."""
    out_parts: list[str] = []
    any_changed = False
    need_prefix_for_next_planned = False
    i = 0
    while i < len(items):
        cur = items[i]
        # Pair cur with next if next is linked by a range dash.
        if i + 1 < len(items) and items[i + 1].is_range:
            nxt = items[i + 1]
            rendered, ch, ends_planned = rewrite_range(
                cur,
                nxt,
                targets,
                warnings,
                context,
                prefix_if_planned=need_prefix_for_next_planned,
            )
            if ch:
                any_changed = True
            need_prefix_for_next_planned = (not ends_planned) and any_changed
            out_parts.append(cur.sep_before + rendered)
            i += 2
            continue

        new_status = cur.status
        if cur.status == "P" and (cur.bip, cur.token) in targets:
            new_status = "I"
            any_changed = True

        prefixed = cur.prefixed
        if new_status == "P" and need_prefix_for_next_planned and not prefixed:
            prefixed = True
            need_prefix_for_next_planned = False
        elif new_status == "I" and cur.status == "P":
            need_prefix_for_next_planned = True

        out_parts.append(
            cur.sep_before
            + format_token(cur.bip, new_status, cur.token, prefixed, cur.backticked)
        )
        i += 1

    return "".join(out_parts), any_changed


def rewrite_text(
    text: str,
    targets: set[tuple[str, str]],
    warnings: list[str],
    file_label: str,
) -> tuple[str, int]:
    """Rewrite all targeted BIP###-P# chains in text. Returns (new_text, num_replacements)."""
    out: list[str] = []
    pos = 0
    replacements = 0
    for m in HEAD_RE.finditer(text):
        if m.start() < pos:
            continue
        parsed = parse_chain(text, m.start())
        if parsed is None:
            continue
        items, end_pos = parsed
        bip = items[0].bip
        # Fast path: skip chains whose BIP isn't in targets.
        if not any(t_bip == bip for t_bip, _ in targets):
            continue
        line_no = text.count("\n", 0, m.start()) + 1
        new_chunk, changed = rewrite_chain(
            items, targets, warnings, f"{file_label}:{line_no}"
        )
        if changed:
            out.append(text[pos : m.start()])
            out.append(new_chunk)
            pos = end_pos
            replacements += 1
    if replacements == 0:
        return text, 0
    out.append(text[pos:])
    return "".join(out), replacements


def iter_phases(text: str) -> Iterator[tuple[str, str, str, int]]:
    """Yield (status, BIP, token, offset) for each phase named in text, expanding ranges."""
    pos = 0
    for m in HEAD_RE.finditer(text):
        if m.start() < pos:
            continue
        parsed = parse_chain(text, m.start())
        if parsed is None:
            continue
        items, pos = parsed
        i = 0
        while i < len(items):
            cur = items[i]
            i += 1
            if i < len(items) and items[i].is_range:
                end = items[i]
                i += 1
                same = cur.status == end.status
                tokens = expand_plain_range(cur.token, end.token) if same else None
                if tokens is None:
                    yield cur.status, cur.bip, cur.token, m.start()
                    yield end.status, end.bip, end.token, m.start()
                else:
                    for token in tokens:
                        yield cur.status, cur.bip, token, m.start()
            else:
                yield cur.status, cur.bip, cur.token, m.start()


def collect_phases(text: str) -> tuple[set[Phase], set[Phase]]:
    """Return the (planned, landed) phases named in text."""
    found: dict[str, set[Phase]] = {"P": set(), "I": set()}
    for status, bip, token, _ in iter_phases(text):
        found[status].add((bip, token))
    return found["P"], found["I"]


def phase_key(phase: Phase) -> tuple[str, int, str]:
    return phase[0], *parse_phase_token(phase[1])


def planned_phases(tree: Tree, bip_id: str) -> set[Phase]:
    """Return the phases of a BIP that any live file still calls planned."""
    return {
        phase
        for _, text in tree.live_texts()
        if bip_id in text
        for phase in collect_phases(text)[0]
        if phase[0] == bip_id
    }


def list_planned(tree: Tree, verbose: bool) -> int:
    files_by_id: dict[str, list[str]] = collections.defaultdict(list)
    for name, text in tree.live_texts():
        for status, bip, token, _ in iter_phases(text):
            if status == "P":
                files_by_id[f"{bip}-P{token}"].append(name)

    if not files_by_id:
        print("No planned BIP###-P# references found.")
    for pid, names in sorted(files_by_id.items()):
        files = sorted(set(names))
        if verbose:
            print(f"{pid:12s} ({len(names):3d} refs): {', '.join(files)}")
        else:
            print(f"{pid:12s} ({len(names):3d} refs across {len(files):2d} files)")
    return 0


def strip_chains(text: str) -> str:
    """Remove all BIP###-[PI]# reference chains from text."""
    out: list[str] = []
    pos = 0
    for m in HEAD_RE.finditer(text):
        if m.start() < pos:
            continue
        parsed = parse_chain(text, m.start())
        if not parsed:
            continue
        _, end_pos = parsed
        out.append(text[pos : m.start()])
        pos = end_pos
    out.append(text[pos:])
    return "".join(out)


def find_bare_phase_hints(tree: Tree, targets: set[Phase]) -> list[str]:
    """Check the BIPs' own docs, docs/design/README.md, and AGENTS.md for bare P# mentions."""
    tokens_by_doc: dict[str, set[str]] = {}
    for name in sorted(tree.names):
        if name in (README, "AGENTS.md"):
            tokens_by_doc[name] = {token for _, token in targets}
        elif m := BIP_PATH_RE.match(name):
            tokens = {token for bip, token in targets if bip == f"BIP{m.group(2)}"}
            if tokens:
                tokens_by_doc[name] = tokens

    hints: list[str] = []
    for name, tokens in tokens_by_doc.items():
        cleaned = re.sub(r"RM\d{3,}-P\d+[a-z]?", "", strip_chains(tree.read(name) or ""))
        found = sorted(set(BARE_PHASE_RE.findall(cleaned)) & tokens)
        if found:
            hints.append(
                f"{name} still contains bare shorthand {', '.join('P' + t for t in found)} "
                "(review manually if these refer to implemented phases)"
            )
    return hints


# --- Lifecycle states ---------------------------------------------------------


@dataclass(frozen=True)
class State:
    name: str
    folder: str
    mermaid_class: str
    label: str | None  # first words of the status; None when any will do


STATES = (
    State("draft", "01-drafts", "draft", "Draft"),
    State("decided", "02-decided", "decided", "Decided"),
    State("in-progress", "03-in-progress", "partial", "Partially implemented"),
    State("implemented", "04-implemented", "implemented", "Implemented"),
    State("reference", "05-reference", "reference", "Active"),
    State("archived", ARCHIVED, "archived", None),
)
STATE_BY_FOLDER = {state.folder: state for state in STATES}

BIP_FILE_RE = re.compile(r"^bip(\d{3,})_[a-z0-9_-]+\.md$")
BIP_PATH_RE = re.compile(rf"^{DESIGN}/(0[1-6]-[a-z-]+)/bip(\d{{3,}})_[a-z0-9_-]+\.md$")
BIP_ID_RE = re.compile(r"^BIP\d{3,}$")
MD_LINK_RE = re.compile(r"\]\(([^)#\s]+)(#[^)\s]*)?\)")
ANY_BIP_LINK_RE = re.compile(r"bip\d{3,}_[a-z0-9_-]+\.md")
JAVA_BIP_PATH_RE = re.compile(r"docs/design/(?:0[1-6]-[a-z-]+/)?bip\d{3,}_[a-z0-9_-]+\.md")
INDEX_SECTION_RE = re.compile(r"^###\s+.+?\(`(0[1-6]-[a-z-]+)/`\)\s*$")
INDEX_ROW_RE = re.compile(r"^\|\s+\*\*(BIP\d{3,})\*\*\s+\|\s+\[[^\]]+\]\(([^)]+)\)")
MERMAID_CLASS_RE = re.compile(
    r"^(\s*class\s+)([A-Z0-9,]+)(\s+(draft|decided|partial|implemented|reference|archived))\s*$"
)
MERMAID_CLICK_RE = re.compile(r'^\s*click\s+(BIP\d{3,})\s+"([^"]+)"\s*$')
LABEL = "|".join(re.escape(state.label) for state in STATES if state.label)
# The status of a BIP: a table row or a list item near the top of its document.
DOC_STATUS_RE = re.compile(
    rf"^((?:\|\s*|[-*]\s+)\*\*Status:?\*\*\s*\|?\s*)({LABEL})?(?!\w).*$", re.MULTILINE
)
# The fourth cell of an index row: a status, or the milestones a BIP landed in.
INDEX_STATUS_RE = re.compile(
    rf"({INDEX_ROW_RE.pattern}\s*\|[^|]*\|\s*)({LABEL})?(?!\w).*$", re.MULTILINE
)
JAVA_PATH_ALLOWLIST = {"OptimizationZooTestCase.java", "BipDocsConsistencyTestCase.java"}


def parse_state(raw: str) -> State:
    for state in STATES:
        if raw.lower().rstrip("/") in (state.name, state.folder):
            return state
    names = ", ".join(state.name for state in STATES)
    raise ValueError(f"Invalid state '{raw}' (expected one of: {names})")


def discover_bips(tree: Tree) -> tuple[dict[str, tuple[str, str]], list[str]]:
    """Return ({BIPNNN: (folder, filename)}, errors)."""
    found: dict[str, tuple[str, str]] = {}
    errors: list[str] = []
    folders: set[str] = set()
    for name in sorted(tree.names):
        if not name.startswith(f"{DESIGN}/") or name == README:
            continue
        folder, _, filename = name.removeprefix(f"{DESIGN}/").rpartition("/")
        folders.add(folder)
        if folder not in STATE_BY_FOLDER:
            errors.append(f"{name}: not in a lifecycle folder")
        elif m := BIP_FILE_RE.match(filename):
            bip_id = f"BIP{m.group(1)}"
            if bip_id in found:
                errors.append(f"{name}: duplicates {bip_id} in {found[bip_id][0]}")
            else:
                found[bip_id] = (folder, filename)
        elif filename != ".gitkeep":
            errors.append(f"{name}: unexpected filename")
    for folder in STATE_BY_FOLDER:
        if folder not in folders:
            errors.append(f"Missing lifecycle folder: {DESIGN}/{folder}")
    return found, errors


# --- Rules: check -------------------------------------------------------------


def check_documents(tree: Tree, bips: dict[str, tuple[str, str]]) -> list[str]:
    """Check each BIP's archive banner and status label against its folder."""
    errors: list[str] = []
    for bip_id, (folder, filename) in sorted(bips.items()):
        name = f"{DESIGN}/{folder}/{filename}"
        text = tree.read(name) or ""
        head = text.splitlines()[:8]
        banner = any("> [!NOTE]" in line for line in head) and any(
            line.startswith(">") and "Archived" in line for line in head
        )
        if banner != (folder == ARCHIVED):
            problem = "still has an" if banner else "is missing an"
            errors.append(f"{name}: {problem} Archived `> [!NOTE]` banner below its title")

        label = STATE_BY_FOLDER[folder].label
        status = DOC_STATUS_RE.search(text)
        if label and (status is None or status.group(2) != label):
            errors.append(f"{name}: the Status row must start with '{label}'")
    return errors


def check_phases(tree: Tree, bips: dict[str, tuple[str, str]]) -> list[str]:
    """Check that each phase has one status, and that each BIP's phases match its folder."""
    seen: dict[Phase, dict[str, list[str]]] = collections.defaultdict(
        lambda: {"P": [], "I": []}
    )
    for name, text in tree.live_texts():
        for status, bip, token, offset in iter_phases(text):
            if bip in bips and bips[bip][0] != ARCHIVED:
                line_no = text.count("\n", 0, offset) + 1
                seen[bip, token][status].append(f"{name}:{line_no}")

    def where(places: list[str]) -> str:
        shown = list(dict.fromkeys(places))
        return ", ".join(shown[:3]) + (f" and {len(shown) - 3} more" if len(shown) > 3 else "")

    errors: list[str] = []
    planned: dict[str, list[Phase]] = collections.defaultdict(list)
    for phase in sorted(seen, key=phase_key):
        bip, token = phase
        places = seen[phase]
        if places["P"]:
            planned[bip].append(phase)
        state = STATE_BY_FOLDER[bips[bip][0]].name
        if places["P"] and places["I"]:
            errors.append(
                f"{bip}-P{token} ({where(places['P'])}) is also written {bip}-I{token} "
                f"({where(places['I'])})"
            )
        elif places["P"] and state == "implemented":
            errors.append(f"{bip} is implemented, but {bip}-P{token} remains: {where(places['P'])}")
        elif places["I"] and state in ("draft", "decided"):
            errors.append(f"{bip} is {state}, but {bip}-I{token} landed: {where(places['I'])}")
    for bip, (folder, _) in sorted(bips.items()):
        state = STATE_BY_FOLDER[folder].name
        if state in ("decided", "in-progress") and not planned[bip]:
            errors.append(f"{bip} is {state}, but has no planned {bip}-P# phase")
    return errors


def check_readme(tree: Tree, bips: dict[str, tuple[str, str]]) -> list[str]:
    """Check the index tables, Mermaid classes and Mermaid clicks of docs/design/README.md."""
    readme = tree.read(README) if README in tree.names else None
    if readme is None:
        return [f"Missing {README}"]

    errors: list[str] = []
    index_folder: dict[str, str] = {}
    mermaid_class: dict[str, str] = {}
    mermaid_click: dict[str, str] = {}
    current_folder: str | None = None
    section = ""
    for line_no, line in enumerate(readme.splitlines(), 1):
        if line.startswith("## "):
            section, current_folder = line, None
        elif section.startswith("## BIP index"):
            if m := INDEX_SECTION_RE.match(line):
                current_folder = m.group(1)
            elif (m := INDEX_ROW_RE.match(line)) and current_folder in STATE_BY_FOLDER:
                bip_id, link = m.groups()
                if bip_id in index_folder:
                    errors.append(f"{README}:{line_no}: duplicate index entry for {bip_id}")
                index_folder[bip_id] = current_folder
                if bip_id in bips and link != "/".join(bips[bip_id]):
                    errors.append(
                        f"{README}:{line_no}: {bip_id} links to '{link}', "
                        f"expected '{'/'.join(bips[bip_id])}'"
                    )
                state = STATE_BY_FOLDER[current_folder]
                status = INDEX_STATUS_RE.match(line)
                label = status.group(4) if status else None
                # Implemented BIPs may name the milestones they landed in instead.
                optional = state.name == "implemented" and label is None
                if state.label and label != state.label and not optional:
                    errors.append(
                        f"{README}:{line_no}: the status of {bip_id} must start with "
                        f"'{state.label}'"
                    )
        elif section.startswith("## BIP relationship graph"):
            if m := MERMAID_CLASS_RE.match(line):
                for bip_id in m.group(2).split(","):
                    if bip_id in mermaid_class:
                        errors.append(f"{README}:{line_no}: {bip_id} has several Mermaid classes")
                    mermaid_class[bip_id] = m.group(4)
            elif m := MERMAID_CLICK_RE.match(line):
                mermaid_click[m.group(1)] = m.group(2)

    for bip_id, (folder, filename) in sorted(bips.items()):
        for what, found, expected in (
            ("index section", index_folder, folder),
            ("Mermaid class", mermaid_class, STATE_BY_FOLDER[folder].mermaid_class),
            ("Mermaid click", mermaid_click, f"{folder}/{filename}"),
        ):
            if found.get(bip_id) != expected:
                errors.append(
                    f"{README}: {what} of {bip_id} is '{found.get(bip_id)}', expected '{expected}'"
                )
    for bip_id in sorted((set(index_folder) | set(mermaid_class) | set(mermaid_click)) - set(bips)):
        errors.append(f"{README}: mentions {bip_id}, which does not exist on disk")
    return errors


def check_links(tree: Tree) -> list[str]:
    """Check Markdown links to BIPs, and that Java and ANTLR comments cite path-free IDs."""
    errors: list[str] = []
    for name, text in tree.texts(".md"):
        parent = posixpath.dirname(name)
        for line_no, line in enumerate(text.splitlines(), 1):
            for m in MD_LINK_RE.finditer(line):
                target = m.group(1)
                if target.startswith(("http://", "https://", "mailto:")):
                    continue
                if not ANY_BIP_LINK_RE.search(target):
                    continue
                if posixpath.normpath(posixpath.join(parent, target)) not in tree.names:
                    errors.append(f"{name}:{line_no}: broken BIP link '{target}'")
    for name, text in tree.texts(".java", ".g4"):
        if posixpath.basename(name) in JAVA_PATH_ALLOWLIST:
            continue
        for line_no, line in enumerate(text.splitlines(), 1):
            if m := JAVA_BIP_PATH_RE.search(line):
                errors.append(f"{name}:{line_no}: cite the path-free BIP### ID, not '{m.group(0)}'")
    return errors


def check_tree(tree: Tree) -> list[str]:
    bips, errors = discover_bips(tree)
    return [
        *errors,
        *check_documents(tree, bips),
        *check_phases(tree, bips),
        *check_readme(tree, bips),
        *check_links(tree),
    ]


def run_check(tree: Tree) -> int:
    errors = check_tree(tree)
    if errors:
        for e in errors:
            print(f"ERROR: {e}", file=sys.stderr)
        print(f"Found {len(errors)} BIP consistency error(s).", file=sys.stderr)
        return 1
    print(f"All BIP folders, phases, statuses, links, and {README} entries are consistent.")
    return 0


# --- Changes: set -------------------------------------------------------------


def _bip_sort_key(bip_id: str) -> int:
    return int(bip_id[3:])


def move_index_row(lines: list[str], bip_id: str, new_folder: str) -> list[str]:
    """Move a BIP's row to the index table of new_folder, in numeric order."""
    row = next((line for line in lines if (m := INDEX_ROW_RE.match(line)) and m[1] == bip_id), None)
    if row is None:
        return lines  # check reports it
    lines = [line for line in lines if line is not row]
    folder: str | None = None
    in_table = False
    for i, line in enumerate(lines):
        if m := INDEX_SECTION_RE.match(line.rstrip("\n")):
            folder = m.group(1)
        elif folder == new_folder:
            if re.match(r"^\|\s*:?-", line):
                in_table = True
            elif in_table:
                m = INDEX_ROW_RE.match(line)
                if not m or _bip_sort_key(m.group(1)) > _bip_sort_key(bip_id):
                    return [*lines[:i], row, *lines[i:]]
    return [*lines, row] if in_table else lines


def move_mermaid_class(lines: list[str], bip_id: str, new_class: str) -> list[str]:
    """Move a BIP to the Mermaid `class` line of new_class, adding that line if need be."""
    matches = [MERMAID_CLASS_RE.match(line.rstrip("\n")) for line in lines]
    exists = any(m and m.group(4) == new_class for m in matches)
    out: list[str] = []
    for line, m in zip(lines, matches):
        if m is None:
            out.append(line)
            continue
        members = set(m.group(2).split(","))
        had = bip_id in members
        members.discard(bip_id)
        if m.group(4) == new_class:
            members.add(bip_id)
        if members:
            out.append(f"{m.group(1)}{','.join(sorted(members, key=_bip_sort_key))}{m.group(3)}\n")
        if had and not exists:
            out.append(f"{m.group(1)}{bip_id} {new_class}\n")
    return out


def relink(text: str, folder: str, folders: dict[str, str]) -> str:
    """Rewrite links from a BIP in `folder` to the BIPs in `folders` ({filename: folder})."""

    def replace(m: re.Match[str]) -> str:
        target, fragment = m.group(1), m.group(2) or ""
        filename = posixpath.basename(target)
        if filename not in folders or "docs/design/" in target or "://" in target:
            return m.group(0)
        same = folders[filename] == folder
        return f"]({filename if same else f'../{folders[filename]}/{filename}'}{fragment})"

    return MD_LINK_RE.sub(replace, text)


def move_bip(tree: Tree, bip_id: str, state: State) -> None:
    """Move a BIP to the folder of a state, with its links, index row, class and labels."""
    bips, _ = discover_bips(tree)
    old_folder, filename = bips[bip_id]
    new_folder = state.folder
    doc = f"{DESIGN}/{new_folder}/{filename}"
    if new_folder != old_folder:
        print(f"{bip_id}: {STATE_BY_FOLDER[old_folder].name} -> {state.name} ({doc})")
        tree.move(f"{DESIGN}/{old_folder}/{filename}", doc)
        if not any(name.startswith(f"{DESIGN}/{old_folder}/") for name in tree.names):
            tree.write(f"{DESIGN}/{old_folder}/.gitkeep", "")

        folders = {name: folder for folder, name in bips.values()} | {filename: new_folder}
        for name, text in list(tree.texts()):
            if filename not in text and name != doc:
                continue
            new_text = text.replace(f"{old_folder}/{filename}", f"{new_folder}/{filename}")
            if m := BIP_PATH_RE.match(name):
                # The moved BIP needs all its links to other BIPs adjusted; the others, only this one.
                new_text = relink(
                    new_text, m.group(1), folders if name == doc else {filename: new_folder}
                )
            if new_text != text:
                tree.write(name, new_text)

        lines = (tree.read(README) or "").splitlines(keepends=True)
        lines = move_index_row(lines, bip_id, new_folder)
        lines = move_mermaid_class(lines, bip_id, state.mermaid_class)
        tree.write(README, "".join(lines))

    if state.label:
        text = tree.read(doc) or ""
        if (m := DOC_STATUS_RE.search(text)) and m.group(2):
            tree.write(doc, text[: m.start(2)] + state.label + text[m.end(2) :])
        text = tree.read(README) or ""
        for m in INDEX_STATUS_RE.finditer(text):
            if m.group(2) == bip_id and m.group(4):
                tree.write(README, text[: m.start(4)] + state.label + text[m.end(4) :])
                break


def promote_phases(tree: Tree, targets: set[Phase], warnings: list[str]) -> None:
    """Rewrite references to the targeted phases from BIP###-P# to BIP###-I#."""
    for name, text in list(tree.live_texts()):
        new_text, count = rewrite_text(text, targets, warnings, name)
        if count:
            tree.write(name, new_text)


def plan_state(tree: Tree, specs: list[str], state: State, warnings: list[str]) -> set[Phase]:
    """Set BIPs and phases to a state in memory. Return the phases that became implemented."""
    bips, _ = discover_bips(tree)
    whole: set[str] = set()
    phases: set[Phase] = set()
    for spec in specs:
        if BIP_ID_RE.match(spec.upper()):
            whole.add(spec.upper())
        else:
            phases.update(parse_cli_spec(spec))
    if phases and state.name != "implemented":
        raise ValueError(f"A phase can only be set to implemented, not to {state.name}")
    for bip_id in sorted(whole | {bip for bip, _ in phases}):
        if bip_id not in bips:
            raise ValueError(f"{bip_id} not found under {DESIGN}/")
        if bip_id not in whole and bips[bip_id][0] == ARCHIVED:
            raise ValueError(f"{bip_id} is archived: set the whole BIP to another state first")

    known: set[Phase] = set()
    for _, text in tree.live_texts():
        known.update(*collect_phases(text))
    if unknown := sorted(phases - known, key=phase_key):
        raise ValueError(f"Nothing refers to {', '.join(f'{b}-P{t}' for b, t in unknown)}")

    for bip_id in sorted(whole):
        move_bip(tree, bip_id, state)
        if state.name == "implemented":
            phases |= planned_phases(tree, bip_id)
    if phases:
        promote_phases(tree, phases, warnings)
    for bip_id in sorted({bip for bip, _ in phases} - whole):
        if STATE_BY_FOLDER[bips[bip_id][0]].name != "reference":
            remaining = planned_phases(tree, bip_id)
            move_bip(tree, bip_id, parse_state("in-progress" if remaining else "implemented"))
    return phases


def set_state(tree: Tree, specs: list[str], state: State, dry_run: bool, diff: bool) -> int:
    warnings: list[str] = []
    phases = plan_state(tree, specs, state, warnings)
    for bip, token in sorted(phases, key=phase_key):
        print(f"{bip}-P{token} -> {bip}-I{token}")
    changed = tree.changed()
    for name in changed:
        old_name = tree.moves.get(name, name)
        old, new = tree.original(name) or "", tree.read(name) or ""
        print(f"  {name}" if old_name == name else f"  {old_name} -> {name}")
        if diff:
            sys.stdout.writelines(
                difflib.unified_diff(
                    old.splitlines(keepends=True),
                    new.splitlines(keepends=True),
                    fromfile=f"a/{old_name}",
                    tofile=f"b/{name}",
                )
            )

    sys.stdout.flush()  # keep the plan above the messages when both streams share a pipe
    for warning in warnings:
        print(f"Warning: {warning}", file=sys.stderr)
    errors = check_tree(tree)
    if errors:
        for e in errors:
            print(f"ERROR: {e}", file=sys.stderr)
        print(f"Refused, nothing written: {len(errors)} error(s) would remain.", file=sys.stderr)
        return 1
    if not changed:
        print("Nothing to change.")
        return 0
    if not dry_run:
        tree.apply()
    plural = "s" if len(changed) != 1 else ""
    print(f"{'Would change' if dry_run else 'Changed'} {len(changed)} file{plural}.", flush=True)

    for hint in find_bare_phase_hints(tree, phases) if phases else []:
        print(f"Note: {hint}", file=sys.stderr)
    if README in changed:
        print(
            "Note: only the first words of a status are rewritten. Review the rest in the BIP and "
            f"in {README}, then run `mvn spotless:apply` to realign the tables.",
            file=sys.stderr,
        )
    return 0


# --- Command line -------------------------------------------------------------


def build_parser() -> argparse.ArgumentParser:
    common = argparse.ArgumentParser(add_help=False)
    common.add_argument("--root", help="Repository root directory (default: git root)")

    parser = argparse.ArgumentParser(
        description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter
    )
    commands = parser.add_subparsers(dest="command", required=True, metavar="COMMAND")

    set_ = commands.add_parser("set", parents=[common], help="Change the state of BIPs or phases")
    set_.add_argument(
        "targets",
        nargs="+",
        metavar="TARGET",
        help="BIPs (BIP056), phases (BIP022-P2, BIP008-P6a) or phase ranges (BIP021-P4..P6)",
    )
    set_.add_argument("state", metavar="STATE", help=", ".join(state.name for state in STATES))
    set_.add_argument("-n", "--dry-run", action="store_true", help="Preview without writing")
    set_.add_argument("--diff", action="store_true", help="Print unified diffs of the changes")

    planned = commands.add_parser(
        "planned", parents=[common], help="List the remaining BIP###-P# references"
    )
    planned.add_argument("-v", "--verbose", action="store_true", help="Name the files")

    commands.add_parser("check", parents=[common], help="Verify that states and documents agree")
    return parser


def main(argv: list[str] | None = None) -> int:
    args = build_parser().parse_args(argv)
    tree = Tree(find_repo_root(args.root))
    if args.command == "check":
        return run_check(tree)
    if args.command == "planned":
        return list_planned(tree, args.verbose)
    try:
        return set_state(tree, args.targets, parse_state(args.state), args.dry_run, args.diff)
    except ValueError as e:
        print(f"Error: {e}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
