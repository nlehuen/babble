#!/usr/bin/env python3
"""Verify that moving src/test/batest -> babble-tests/src/test/batest introduced
zero unexpected diffs across all .batest* files matched by relative path.

By default checks strict byte-for-byte identity. With --allow-doc-link-depth,
only permits replacing '(../../../../docs/' with '(../../../../../docs/' outside
fenced code blocks (the +1 directory depth from moving into babble-tests/).

Usage:
    python3 src/tools/verify_batest_move.py [--before origin/master] [--after HEAD]
                                            [--allow-doc-link-depth] [--include-agents]
"""

import argparse
import difflib
import subprocess
import sys


def git_ls_tree(ref: str, prefix: str) -> dict[str, str]:
    """Return {relative_path_under_prefix: blob_sha} for all files under prefix at ref."""
    out = subprocess.check_output(
        ["git", "ls-tree", "-r", "-z", ref, "--", prefix],
        text=True,
    )
    result: dict[str, str] = {}
    pfx = prefix.rstrip("/") + "/"
    for entry in out.split("\0"):
        if not entry:
            continue
        meta, path = entry.split("\t", 1)
        sha = meta.split()[2]
        assert path.startswith(pfx), f"Unexpected path {path!r} outside {pfx!r}"
        result[path[len(pfx):]] = sha
    return result


def git_cat_blob(sha: str) -> str:
    return subprocess.check_output(["git", "cat-file", "blob", sha], text=True)


def adjust_prose_doc_links(text: str) -> str:
    """Apply the exact expected +1 parent depth to prose markdown links to docs/."""
    out: list[str] = []
    in_fence = False
    for line in text.splitlines(keepends=True):
        if line.lstrip().startswith("```"):
            in_fence = not in_fence
            out.append(line)
        elif in_fence:
            out.append(line)
        else:
            out.append(line.replace("(../../../../docs/", "(../../../../../docs/"))
    return "".join(out)


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--before", default="origin/master", help="Git ref before move")
    ap.add_argument("--after", default="HEAD", help="Git ref after move")
    ap.add_argument("--before-dir", default="src/test/batest")
    ap.add_argument("--after-dir", default="babble-tests/src/test/batest")
    ap.add_argument(
        "--allow-doc-link-depth",
        action="store_true",
        help="Allow only prose '(../../../../docs/' -> '(../../../../../docs/' adjustments",
    )
    ap.add_argument(
        "--include-agents",
        action="store_true",
        help="Also compare batest/AGENTS.md (excluded by default to check only *.batest*)",
    )
    args = ap.parse_args()

    before = git_ls_tree(args.before, args.before_dir)
    after = git_ls_tree(args.after, args.after_dir)

    if not args.include_agents:
        before = {k: v for k, v in before.items() if k.endswith((".batest", ".batest.md"))}
        after = {k: v for k, v in after.items() if k.endswith((".batest", ".batest.md"))}

    missing = sorted(set(before) - set(after))
    added = sorted(set(after) - set(before))
    common = sorted(set(before) & set(after))

    exact_identical = 0
    doc_link_only = 0
    changed: list[tuple[str, list[str]]] = []

    for rel in common:
        if before[rel] == after[rel]:
            exact_identical += 1
            continue
        b_text = git_cat_blob(before[rel])
        a_text = git_cat_blob(after[rel])
        if args.allow_doc_link_depth and adjust_prose_doc_links(b_text) == a_text:
            doc_link_only += 1
            continue
        diff = list(
            difflib.unified_diff(
                b_text.splitlines(keepends=True),
                a_text.splitlines(keepends=True),
                fromfile=f"{args.before}:{args.before_dir}/{rel}",
                tofile=f"{args.after}:{args.after_dir}/{rel}",
                n=1,
            )
        )
        changed.append((rel, diff))

    print(f"Compared {args.before}:{args.before_dir} vs {args.after}:{args.after_dir}")
    print(f"  Before files        : {len(before)}")
    print(f"  After files         : {len(after)}")
    print(f"  Missing             : {len(missing)}")
    print(f"  Added               : {len(added)}")
    print(f"  Byte-identical      : {exact_identical} / {len(common)}")
    if args.allow_doc_link_depth:
        print(f"  Prose docs/-link +1 : {doc_link_only} / {len(common)}")
    print(f"  Unexpected diffs    : {len(changed)}")

    if missing:
        print("\nMISSING FILES:")
        for m in missing:
            print(f"  - {m}")
    if added:
        print("\nADDED FILES:")
        for a in added:
            print(f"  + {a}")
    if changed:
        print("\nUNEXPECTED DIFFS:")
        for rel, diff in changed:
            print(f"\n--- {rel} ---")
            sys.stdout.writelines(diff)

    return 0 if (not missing and not added and not changed) else 1


if __name__ == "__main__":
    raise SystemExit(main())
