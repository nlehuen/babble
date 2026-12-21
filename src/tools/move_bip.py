#!/usr/bin/env python3
"""Move a BIP between docs/design/ lifecycle subfolders or verify repository consistency.

Lifecycle folders under docs/design/:
  01-drafts       (Mermaid class: draft)
  02-decided      (Mermaid class: decided)
  03-in-progress  (Mermaid class: partial)
  04-implemented  (Mermaid class: implemented)
  05-reference    (Mermaid class: reference)
  06-archived     (Mermaid class: archived)

Examples:
  python3 src/tools/move_bip.py --dry-run BIP056 03-in-progress
  python3 src/tools/move_bip.py BIP056 04-implemented
  python3 src/tools/move_bip.py --check
"""

from __future__ import annotations

import argparse
import os
import re
import shutil
import subprocess
import sys
from pathlib import Path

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

IGNORED_DIRS = {".git", "target", "__pycache__", ".idea", ".vscode", "node_modules"}
JAVA_PATH_ALLOWLIST = {"OptimizationZooTestCase.java", "BipDocsConsistencyTestCase.java"}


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
    return Path(__file__).resolve().parents[2]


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


def iter_repo_files(root: Path) -> list[Path]:
    files: list[Path] = []
    for dirpath, dirnames, filenames in os.walk(root):
        dirnames[:] = sorted(d for d in dirnames if d not in IGNORED_DIRS)
        for fn in sorted(filenames):
            p = Path(dirpath) / fn
            if p.is_file():
                files.append(p)
    return files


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


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="Move a BIP between docs/design/ lifecycle folders or check repository consistency."
    )
    parser.add_argument("bip", nargs="?", help="BIP identifier (e.g. BIP056)")
    parser.add_argument(
        "target",
        nargs="?",
        help="Target folder (01-drafts..06-archived or alias like implemented/archived)",
    )
    parser.add_argument("--check", action="store_true", help="Verify BIP folders, README, and links")
    parser.add_argument("-n", "--dry-run", action="store_true", help="Preview changes without writing")
    parser.add_argument("--root", help="Repository root directory (default: git root)")
    args = parser.parse_args(argv)

    root = find_repo_root(args.root)

    if args.check:
        errors = check_repo(root)
        if errors:
            for e in errors:
                print(f"ERROR: {e}", file=sys.stderr)
            print(f"Found {len(errors)} BIP documentation consistency error(s).", file=sys.stderr)
            return 1
        print("All BIP folders, docs/design/README.md entries, and links are consistent.")
        return 0

    if not args.bip or not args.target:
        parser.error("Provide <BIP> <TARGET_FOLDER> or --check")

    try:
        bip_id = normalize_bip_id(args.bip)
        new_folder = normalize_folder(args.target)
    except ValueError as e:
        print(f"Error: {e}", file=sys.stderr)
        return 2

    return move_bip(root, bip_id, new_folder, args.dry_run)


if __name__ == "__main__":
    raise SystemExit(main())
