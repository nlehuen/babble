#!/usr/bin/env python3
"""Manage Babble Improvement Proposals (BIPs): phases, lifecycle folders and links.

Commands:
  promote  Rewrite planned phase references (BIP###-P#) to implemented (BIP###-I#)
           across the repository (documentation, code comments, .ba/.batest files).
  planned  List the BIP###-P# references that remain.
  move     Move a BIP to another docs/design/ lifecycle folder and rewrite its links,
           its docs/design/README.md index row, and its Mermaid class and click target.
  check    Verify BIP folders, docs/design/README.md, and links.

Lifecycle folders under docs/design/:
  01-drafts       (Mermaid class: draft)
  02-decided      (Mermaid class: decided)
  03-in-progress  (Mermaid class: partial)
  04-implemented  (Mermaid class: implemented)
  05-reference    (Mermaid class: reference)
  06-archived     (Mermaid class: archived)

Examples:
  python3 src/tools/bip.py promote --dry-run --diff BIP014-P3..P5
  python3 src/tools/bip.py promote BIP022-P2 BIP021-P4..P6
  python3 src/tools/bip.py planned
  python3 src/tools/bip.py move --dry-run BIP056 03-in-progress
  python3 src/tools/bip.py move BIP056 implemented
  python3 src/tools/bip.py check
"""

from __future__ import annotations

import argparse
import collections
import difflib
import os
import re
import shutil
import subprocess
import sys
from dataclasses import dataclass
from pathlib import Path

IGNORED_DIRS = {".git", "target", "__pycache__", ".idea", ".vscode", "node_modules"}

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
            ["git", "-C", str(root), "ls-files", "-z", "--cached", "--others", "--exclude-standard"],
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


# --- Phase references: promote and planned --------------------------------------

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


def iter_phase_files(root: Path) -> list[Path]:
    """Return the files whose phase references are live: no archived BIPs, nor this tool."""
    archived = root / "docs" / "design" / "06-archived"
    tool = Path(__file__).resolve()
    skipped = {tool, tool.parent / "test_bip.py"}
    return [
        p
        for p in iter_repo_files(root)
        if not p.is_relative_to(archived) and p.resolve() not in skipped
    ]


def list_planned(root: Path, verbose: bool) -> int:
    counts: collections.Counter[str] = collections.Counter()
    files_by_id: dict[str, set[str]] = collections.defaultdict(set)

    for path in iter_phase_files(root):
        text = read_text_file(path)
        if text is None:
            continue
        rel = str(path.relative_to(root))
        pos = 0
        for m in HEAD_RE.finditer(text):
            if m.start() < pos:
                continue
            parsed = parse_chain(text, m.start())
            if not parsed:
                continue
            items, end_pos = parsed
            pos = end_pos
            bip = items[0].bip
            i = 0
            while i < len(items):
                cur = items[i]
                if i + 1 < len(items) and items[i + 1].is_range:
                    nxt = items[i + 1]
                    if cur.status == "P" and nxt.status == "P":
                        expanded = expand_plain_range(cur.token, nxt.token)
                        if expanded is not None:
                            for tok in expanded:
                                pid = f"{bip}-P{tok}"
                                counts[pid] += 1
                                files_by_id[pid].add(rel)
                        else:
                            for tok in (cur.token, nxt.token):
                                pid = f"{bip}-P{tok}"
                                counts[pid] += 1
                                files_by_id[pid].add(rel)
                    i += 2
                    continue
                if cur.status == "P":
                    pid = f"{bip}-P{cur.token}"
                    counts[pid] += 1
                    files_by_id[pid].add(rel)
                i += 1

    if not counts:
        print("No planned BIP###-P# references found.")
        return 0

    for pid in sorted(counts):
        if verbose:
            flist = ", ".join(sorted(files_by_id[pid]))
            print(f"{pid:12s} ({counts[pid]:3d} refs): {flist}")
        else:
            print(f"{pid:12s} ({counts[pid]:3d} refs across {len(files_by_id[pid]):2d} files)")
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


def find_bare_phase_hints(
    root: Path,
    targets: set[tuple[str, str]],
    rewritten_texts: dict[Path, str],
) -> list[str]:
    """Check BIP own docs, docs/design/README.md, and AGENTS.md for bare P# mentions."""
    hints: list[str] = []
    by_bip: dict[str, set[str]] = collections.defaultdict(set)
    for bip, tok in targets:
        by_bip[bip].add(tok)

    candidates: list[tuple[Path, set[str]]] = []
    design_dir = root / "docs" / "design"
    for bip, toks in sorted(by_bip.items()):
        bip_lower = bip.lower()
        if design_dir.is_dir():
            for p in sorted(design_dir.rglob(f"{bip_lower}_*.md")):
                candidates.append((p.resolve(), toks))
    all_toks = {tok for _, tok in targets}
    for extra in (design_dir / "README.md", root / "AGENTS.md"):
        if extra.is_file():
            candidates.append((extra.resolve(), all_toks))

    for path, toks in candidates:
        text = rewritten_texts.get(path)
        if text is None:
            text = read_text_file(path)
        if text is None:
            continue
        cleaned = strip_chains(text)
        cleaned = re.sub(r"RM\d{3,}-P\d+[a-z]?", "", cleaned)
        found = sorted(
            {
                f"P{m.group(1)}"
                for m in re.finditer(r"(?<![A-Za-z0-9_-])P(\d+[a-z]?)(?![A-Za-z0-9_])", cleaned)
                if m.group(1) in toks
            }
        )
        if found:
            rel = str(path.relative_to(root))
            hints.append(
                f"Note: {rel} still contains bare shorthand {', '.join(found)} "
                "(review manually if these refer to implemented phases)"
            )
    return hints


def promote_phases(
    root: Path,
    targets: set[tuple[str, str]],
    dry_run: bool,
    diff: bool,
    verbose: bool,
) -> int:
    warnings: list[str] = []
    rewritten_texts: dict[Path, str] = {}
    changed_files = 0
    total_replacements = 0

    for path in iter_phase_files(root):
        text = read_text_file(path)
        if text is None:
            continue
        rel = str(path.relative_to(root))
        new_text, count = rewrite_text(text, targets, warnings, rel)
        if count == 0:
            continue
        rewritten_texts[path] = new_text
        changed_files += 1
        total_replacements += count
        if diff:
            lines = difflib.unified_diff(
                text.splitlines(keepends=True),
                new_text.splitlines(keepends=True),
                fromfile=f"a/{rel}",
                tofile=f"b/{rel}",
            )
            sys.stdout.writelines(lines)
        elif verbose or dry_run:
            print(f"{rel} ({count} replacement{'s' if count != 1 else ''})")

        if not dry_run:
            path.write_text(new_text, encoding="utf-8")

    for w in warnings:
        print(f"Warning: {w}", file=sys.stderr)

    action = "Would update" if dry_run else "Updated"
    print(
        f"{action} {changed_files} file{'s' if changed_files != 1 else ''} "
        f"({total_replacements} replacement{'s' if total_replacements != 1 else ''})."
    )

    if changed_files > 0:
        for hint in find_bare_phase_hints(root, targets, rewritten_texts):
            print(hint, file=sys.stderr)

    return 0


# --- Lifecycle folders: move and check -----------------------------------------

FOLDERS: dict[str, str] = {
    "01-drafts": "draft",
    "02-decided": "decided",
    "03-in-progress": "partial",
    "04-implemented": "implemented",
    "05-reference": "reference",
    "06-archived": "archived",
}

FOLDER_ALIASES: dict[str, str] = {
    "drafts": "01-drafts",
    "draft": "01-drafts",
    "decided": "02-decided",
    "in-progress": "03-in-progress",
    "in_progress": "03-in-progress",
    "partial": "03-in-progress",
    "implemented": "04-implemented",
    "reference": "05-reference",
    "archived": "06-archived",
    "archive": "06-archived",
}

BIP_FILE_RE = re.compile(r"^(bip(\d{3,})_[a-z0-9_-]+\.md)$")
BIP_ID_RE = re.compile(r"^BIP(\d{3,})$", re.IGNORECASE)
MD_LINK_RE = re.compile(r"\]\(([^)#\s]+)(#[^)\s]*)?\)")
ANY_BIP_LINK_RE = re.compile(r"bip\d{3,}_[a-z0-9_-]+\.md")
JAVA_BIP_PATH_RE = re.compile(r"docs/design/(?:0[1-6]-[a-z-]+/)?bip\d{3,}_[a-z0-9_-]+\.md")
INDEX_SECTION_RE = re.compile(r"^###\s+.+?\(`(0[1-6]-[a-z-]+)/`\)\s*$")
INDEX_ROW_RE = re.compile(r"^\|\s+\*\*(BIP\d{3,})\*\*\s+\|\s+\[[^\]]+\]\(([^)]+)\)")
MERMAID_CLASS_RE = re.compile(r"^(\s*class\s+)([A-Z0-9,]+)(\s+(draft|decided|partial|implemented|reference|archived))\s*$")
MERMAID_CLICK_RE = re.compile(r'^\s*click\s+(BIP\d{3,})\s+"([^"]+)"\s*$')

JAVA_PATH_ALLOWLIST = {"OptimizationZooTestCase.java", "BipDocsConsistencyTestCase.java"}


def normalize_bip_id(raw: str) -> str:
    m = BIP_ID_RE.match(raw.strip())
    if not m:
        raise ValueError(f"Invalid BIP identifier '{raw}' (expected e.g. BIP056)")
    return f"BIP{int(m.group(1)):03d}"


def normalize_folder(raw: str) -> str:
    cleaned = raw.strip().rstrip("/")
    if cleaned in FOLDERS:
        return cleaned
    if cleaned in FOLDER_ALIASES:
        return FOLDER_ALIASES[cleaned]
    valid = ", ".join(FOLDERS)
    raise ValueError(f"Invalid target folder '{raw}' (expected one of: {valid})")


def discover_bips(design_dir: Path) -> tuple[dict[str, tuple[str, Path]], list[str]]:
    """Return ({BIPNNN: (folder, path)}, errors)."""
    found: dict[str, tuple[str, Path]] = {}
    errors: list[str] = []

    if not design_dir.is_dir():
        return found, [f"Missing design directory: {design_dir}"]

    for entry in sorted(design_dir.iterdir()):
        if entry.name == "README.md":
            continue
        if entry.is_file():
            errors.append(f"Stray file at docs/design root: {entry.name}")
            continue
        if entry.is_dir() and entry.name not in FOLDERS:
            errors.append(f"Unexpected subdirectory under docs/design: {entry.name}")
            continue

    for folder in FOLDERS:
        sub = design_dir / folder
        if not sub.is_dir():
            errors.append(f"Missing lifecycle folder: docs/design/{folder}")
            continue
        for entry in sorted(sub.iterdir()):
            if entry.name == ".gitkeep":
                continue
            if not entry.is_file():
                errors.append(f"Unexpected non-file entry in docs/design/{folder}: {entry.name}")
                continue
            m = BIP_FILE_RE.match(entry.name)
            if not m:
                errors.append(f"Unexpected filename in docs/design/{folder}: {entry.name}")
                continue
            bip_id = f"BIP{m.group(2)}"
            if bip_id in found:
                prev_folder, prev_path = found[bip_id]
                errors.append(
                    f"Duplicate {bip_id}: {prev_folder}/{prev_path.name} and {folder}/{entry.name}"
                )
            else:
                found[bip_id] = (folder, entry)

    return found, errors


def check_repo(root: Path) -> list[str]:
    design_dir = root / "docs" / "design"
    bips, errors = discover_bips(design_dir)

    # 1. Check archived banners
    for bip_id, (folder, path) in sorted(bips.items()):
        if folder == "06-archived":
            head = path.read_text(encoding="utf-8").splitlines()[:8]
            if not any("> [!NOTE]" in line for line in head) or not any(
                "Archived" in line for line in head
            ):
                errors.append(
                    f"{bip_id} ({folder}/{path.name}) is missing an Archived `> [!NOTE]` banner at the top"
                )

    # 2. Check docs/design/README.md index tables, Mermaid classes, and Mermaid clicks
    readme_path = design_dir / "README.md"
    if not readme_path.is_file():
        errors.append("Missing docs/design/README.md")
    else:
        readme_lines = readme_path.read_text(encoding="utf-8").splitlines()
        index_folder_by_bip: dict[str, str] = {}
        current_folder: str | None = None
        in_index = False
        in_graph = False
        mermaid_class_by_bip: dict[str, str] = {}
        mermaid_click_by_bip: dict[str, str] = {}

        for line_no, line in enumerate(readme_lines, 1):
            if line.startswith("## BIP index"):
                in_index = True
                in_graph = False
                current_folder = None
                continue
            if line.startswith("## BIP relationship graph"):
                in_index = False
                in_graph = True
                current_folder = None
                continue
            if line.startswith("## "):
                in_index = False
                in_graph = False
                current_folder = None
                continue

            if in_index:
                sm = INDEX_SECTION_RE.match(line)
                if sm:
                    current_folder = sm.group(1)
                    continue
                rm = INDEX_ROW_RE.match(line)
                if rm and current_folder is not None:
                    bip_id, link = rm.group(1), rm.group(2)
                    if bip_id in index_folder_by_bip:
                        errors.append(
                            f"docs/design/README.md:{line_no}: duplicate index entry for {bip_id}"
                        )
                    index_folder_by_bip[bip_id] = current_folder
                    if bip_id in bips:
                        exp_folder, exp_path = bips[bip_id]
                        exp_link = f"{exp_folder}/{exp_path.name}"
                        if link != exp_link:
                            errors.append(
                                f"docs/design/README.md:{line_no}: {bip_id} links to '{link}', expected '{exp_link}'"
                            )

            if in_graph:
                cm = MERMAID_CLASS_RE.match(line)
                if cm:
                    cls = cm.group(4)
                    for bip_id in cm.group(2).split(","):
                        if bip_id in mermaid_class_by_bip:
                            errors.append(
                                f"docs/design/README.md:{line_no}: {bip_id} assigned multiple Mermaid classes"
                            )
                        mermaid_class_by_bip[bip_id] = cls
                    continue
                km = MERMAID_CLICK_RE.match(line)
                if km:
                    mermaid_click_by_bip[km.group(1)] = km.group(2)

        for bip_id, (folder, path) in sorted(bips.items()):
            exp_class = FOLDERS[folder]
            exp_link = f"{folder}/{path.name}"
            if index_folder_by_bip.get(bip_id) != folder:
                errors.append(
                    f"docs/design/README.md: {bip_id} is in folder '{folder}' but index section is '{index_folder_by_bip.get(bip_id)}'"
                )
            if mermaid_class_by_bip.get(bip_id) != exp_class:
                errors.append(
                    f"docs/design/README.md: {bip_id} is in folder '{folder}' (expected Mermaid class '{exp_class}'), got '{mermaid_class_by_bip.get(bip_id)}'"
                )
            if mermaid_click_by_bip.get(bip_id) != exp_link:
                errors.append(
                    f"docs/design/README.md: {bip_id} Mermaid click is '{mermaid_click_by_bip.get(bip_id)}', expected '{exp_link}'"
                )

        for extra in sorted(set(index_folder_by_bip) - set(bips)):
            errors.append(f"docs/design/README.md: index lists {extra} which does not exist on disk")
        for extra in sorted(set(mermaid_class_by_bip) - set(bips)):
            errors.append(f"docs/design/README.md: Mermaid graph assigns class to missing {extra}")
        for extra in sorted(set(mermaid_click_by_bip) - set(bips)):
            errors.append(f"docs/design/README.md: Mermaid click targets missing {extra}")

    # 3. Check Markdown BIP links and Java/ANTLR path-free comment rule
    for path in iter_repo_files(root):
        rel = str(path.relative_to(root))
        if path.suffix == ".md":
            text = path.read_text(encoding="utf-8", errors="replace")
            for line_no, line in enumerate(text.splitlines(), 1):
                for m in MD_LINK_RE.finditer(line):
                    target = m.group(1)
                    if target.startswith(("http://", "https://", "mailto:")):
                        continue
                    if not ANY_BIP_LINK_RE.search(target):
                        continue
                    resolved = (path.parent / target).resolve()
                    if not resolved.is_file():
                        errors.append(f"{rel}:{line_no}: broken BIP link '{target}'")
        elif path.suffix in {".java", ".g4"} and path.name not in JAVA_PATH_ALLOWLIST:
            text = path.read_text(encoding="utf-8", errors="replace")
            for line_no, line in enumerate(text.splitlines(), 1):
                m = JAVA_BIP_PATH_RE.search(line)
                if m:
                    errors.append(
                        f"{rel}:{line_no}: use path-free BIP### ID instead of '{m.group(0)}'"
                    )

    return errors


def _bip_sort_key(bip_id: str) -> int:
    return int(bip_id[3:])


def update_readme_for_move(
    readme_text: str,
    bip_id: str,
    filename: str,
    old_folder: str,
    new_folder: str,
) -> str:
    old_rel = f"{old_folder}/{filename}"
    new_rel = f"{new_folder}/{filename}"
    text = readme_text.replace(old_rel, new_rel)

    old_class = FOLDERS[old_folder]
    new_class = FOLDERS[new_folder]

    # 1. Move the index table row from old_folder section to new_folder section
    lines = text.splitlines(keepends=True)
    extracted_row: str | None = None
    filtered: list[str] = []
    in_index = False
    current_folder: str | None = None

    for line in lines:
        if line.startswith("## BIP index"):
            in_index = True
            current_folder = None
        elif line.startswith("## "):
            in_index = False
            current_folder = None
        elif in_index:
            sm = INDEX_SECTION_RE.match(line.rstrip("\n"))
            if sm:
                current_folder = sm.group(1)
            else:
                rm = INDEX_ROW_RE.match(line)
                if rm and rm.group(1) == bip_id and current_folder == old_folder:
                    extracted_row = line
                    continue
        filtered.append(line)

    if extracted_row is not None:
        out_lines: list[str] = []
        in_index = False
        current_folder = None
        in_target_table = False
        inserted = False
        target_num = _bip_sort_key(bip_id)

        for line in filtered:
            if line.startswith("## BIP index"):
                in_index = True
                current_folder = None
            elif line.startswith("## "):
                if in_target_table and not inserted:
                    out_lines.append(extracted_row)
                    inserted = True
                    in_target_table = False
                in_index = False
                current_folder = None
            elif in_index:
                sm = INDEX_SECTION_RE.match(line.rstrip("\n"))
                if sm:
                    if in_target_table and not inserted:
                        out_lines.append(extracted_row)
                        inserted = True
                        in_target_table = False
                    current_folder = sm.group(1)
                elif current_folder == new_folder:
                    if line.startswith("|---"):
                        in_target_table = True
                    elif in_target_table:
                        rm = INDEX_ROW_RE.match(line)
                        if rm:
                            if not inserted and _bip_sort_key(rm.group(1)) > target_num:
                                out_lines.append(extracted_row)
                                inserted = True
                        elif not inserted:
                            out_lines.append(extracted_row)
                            inserted = True
                            in_target_table = False
            out_lines.append(line)

        if in_target_table and not inserted:
            out_lines.append(extracted_row)
        lines = out_lines

    # 2. Update Mermaid class assignment lines
    updated_lines: list[str] = []
    for line in lines:
        cm = MERMAID_CLASS_RE.match(line.rstrip("\n"))
        if cm:
            prefix, members_str, suffix, cls = cm.group(1), cm.group(2), cm.group(3), cm.group(4)
            members = [m for m in members_str.split(",") if m]
            if cls == old_class and bip_id in members:
                members.remove(bip_id)
                if members:
                    updated_lines.append(f"{prefix}{','.join(members)}{suffix}\n")
                continue
            if cls == new_class and bip_id not in members:
                members.append(bip_id)
                members.sort(key=_bip_sort_key)
                updated_lines.append(f"{prefix}{','.join(members)}{suffix}\n")
                continue
        updated_lines.append(line)

    return "".join(updated_lines)


def move_bip(root: Path, bip_id: str, new_folder: str, dry_run: bool) -> int:
    design_dir = root / "docs" / "design"
    bips, _ = discover_bips(design_dir)
    if bip_id not in bips:
        print(f"Error: {bip_id} not found under docs/design/", file=sys.stderr)
        return 2

    old_folder, old_path = bips[bip_id]
    filename = old_path.name
    if old_folder == new_folder:
        print(f"{bip_id} is already in docs/design/{new_folder}/")
        return 0

    new_dir = design_dir / new_folder
    new_path = new_dir / filename
    bips_after = dict(bips)
    bips_after[bip_id] = (new_folder, new_path)

    # Plan content updates across all Markdown files
    pending_writes: dict[Path, str] = {}

    for path in iter_repo_files(root):
        if path.suffix != ".md":
            continue
        text = path.read_text(encoding="utf-8")
        new_text = text

        if path == design_dir / "README.md":
            new_text = update_readme_for_move(text, bip_id, filename, old_folder, new_folder)
        elif path == old_path:
            # Update links inside the moved BIP itself (other BIPs' relative paths change)
            def repl_self(m: re.Match[str]) -> str:
                target, frag = m.group(1), m.group(2) or ""
                if target.startswith(("http://", "https://", "mailto:")):
                    return m.group(0)
                bm = ANY_BIP_LINK_RE.search(target)
                if not bm:
                    return m.group(0)
                target_name = bm.group(0)
                for _, (t_folder, t_path) in bips_after.items():
                    if t_path.name == target_name:
                        new_t = target_name if t_folder == new_folder else f"../{t_folder}/{target_name}"
                        return f"]({new_t}{frag})"
                return m.group(0)

            new_text = MD_LINK_RE.sub(repl_self, text)
            new_text = new_text.replace(f"docs/design/{old_folder}/{filename}", f"docs/design/{new_folder}/{filename}")
        elif path.parent.parent == design_dir and path.parent.name in FOLDERS:
            cur_folder = path.parent.name
            expected_rel = filename if cur_folder == new_folder else f"../{new_folder}/{filename}"

            def repl_sibling(m: re.Match[str]) -> str:
                target, frag = m.group(1), m.group(2) or ""
                if target.endswith(filename) and not target.startswith(("http://", "https://")):
                    if "docs/design/" in target:
                        return f"]({target.replace(f'docs/design/{old_folder}/{filename}', f'docs/design/{new_folder}/{filename}')}{frag})"
                    return f"]({expected_rel}{frag})"
                return m.group(0)

            new_text = MD_LINK_RE.sub(repl_sibling, text)
            new_text = new_text.replace(f"docs/design/{old_folder}/{filename}", f"docs/design/{new_folder}/{filename}")
        else:
            new_text = text.replace(f"design/{old_folder}/{filename}", f"design/{new_folder}/{filename}")

        if new_text != text:
            pending_writes[path] = new_text

    action = "Would move" if dry_run else "Moved"
    print(f"{action} docs/design/{old_folder}/{filename} -> docs/design/{new_folder}/{filename}")
    for p in sorted(pending_writes):
        rel = p.relative_to(root)
        verb = "Would update" if dry_run else "Updated"
        print(f"  {verb} {rel}")

    if not dry_run:
        new_dir.mkdir(parents=True, exist_ok=True)
        # Apply text updates before or after move cleanly
        moved_self_content = pending_writes.pop(old_path, None)
        git_moved = False
        if (root / ".git").exists():
            try:
                subprocess.check_call(
                    ["git", "-C", str(root), "mv", str(old_path.relative_to(root)), str(new_path.relative_to(root))],
                    stdout=subprocess.DEVNULL,
                    stderr=subprocess.DEVNULL,
                )
                git_moved = True
            except (subprocess.CalledProcessError, FileNotFoundError):
                pass
        if not git_moved:
            shutil.move(str(old_path), str(new_path))
        if moved_self_content is not None:
            new_path.write_text(moved_self_content, encoding="utf-8")
        for p, content in pending_writes.items():
            p.write_text(content, encoding="utf-8")

    if new_folder == "06-archived":
        print(
            f"Note: remember to add a `> [!NOTE]` Archived banner below the title of "
            f"docs/design/06-archived/{filename} pointing to its replacement."
        )
    elif old_folder == "06-archived":
        print(
            f"Note: remember to remove the `> [!NOTE]` Archived banner from "
            f"docs/design/{new_folder}/{filename}."
        )

    return 0


def run_check(root: Path) -> int:
    errors = check_repo(root)
    if errors:
        for e in errors:
            print(f"ERROR: {e}", file=sys.stderr)
        print(f"Found {len(errors)} BIP documentation consistency error(s).", file=sys.stderr)
        return 1
    print("All BIP folders, docs/design/README.md entries, and links are consistent.")
    return 0


# --- Command line -------------------------------------------------------------


def build_parser() -> argparse.ArgumentParser:
    common = argparse.ArgumentParser(add_help=False)
    common.add_argument("--root", help="Repository root directory (default: git root)")
    writes = argparse.ArgumentParser(add_help=False)
    writes.add_argument(
        "-n", "--dry-run", action="store_true", help="Preview changes without writing"
    )

    parser = argparse.ArgumentParser(
        description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter
    )
    commands = parser.add_subparsers(dest="command", required=True, metavar="COMMAND")

    promote = commands.add_parser(
        "promote",
        parents=[common, writes],
        help="Rewrite BIP###-P# references to BIP###-I#",
    )
    promote.add_argument(
        "phases",
        nargs="+",
        metavar="PHASE",
        help="Planned phase ID(s) or ranges (e.g. BIP022-P2, BIP021-P4..P6, BIP008-P6a)",
    )
    promote.add_argument("--diff", action="store_true", help="Print unified diffs of changes")
    promote.add_argument("-v", "--verbose", action="store_true", help="Print per-file counts")

    planned = commands.add_parser(
        "planned", parents=[common], help="List the remaining BIP###-P# references"
    )
    planned.add_argument("-v", "--verbose", action="store_true", help="Name the files")

    move = commands.add_parser(
        "move", parents=[common, writes], help="Move a BIP to another lifecycle folder"
    )
    move.add_argument("bip", metavar="BIP", help="BIP identifier (e.g. BIP056)")
    move.add_argument(
        "folder",
        metavar="FOLDER",
        help="Target folder (01-drafts..06-archived, or an alias like implemented or archived)",
    )

    commands.add_parser(
        "check", parents=[common], help="Verify BIP folders, docs/design/README.md, and links"
    )
    return parser


def main(argv: list[str] | None = None) -> int:
    args = build_parser().parse_args(argv)
    root = find_repo_root(args.root)

    if args.command == "check":
        return run_check(root)
    if args.command == "planned":
        return list_planned(root, args.verbose)

    try:
        if args.command == "promote":
            targets = {target for spec in args.phases for target in parse_cli_spec(spec)}
        else:
            bip_id, folder = normalize_bip_id(args.bip), normalize_folder(args.folder)
    except ValueError as e:
        print(f"Error: {e}", file=sys.stderr)
        return 2

    if args.command == "promote":
        return promote_phases(root, targets, args.dry_run, args.diff, args.verbose)
    return move_bip(root, bip_id, folder, args.dry_run)


if __name__ == "__main__":
    raise SystemExit(main())
