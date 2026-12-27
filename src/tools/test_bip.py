#!/usr/bin/env python3
"""Unit tests for src/tools/bip.py."""

from __future__ import annotations

import io
import subprocess
import tempfile
import unittest
from contextlib import redirect_stderr, redirect_stdout
from pathlib import Path

import bip as tool


SAMPLE_README = """# BIPs

## BIP index

### Drafts (`01-drafts/`)

| BIP | Title | Date | Status | Summary |
|---|---|---|---|---|
| **BIP001** | [First](01-drafts/bip001_first.md) | 2026-01-01 | Draft | First draft. |

### Decided (`02-decided/`)

| BIP | Title | Date | Status | Summary |
|---|---|---|---|---|
| **BIP002** | [Second](02-decided/bip002_second.md) | 2026-01-02 | Decided | Second decided. |

### In progress (`03-in-progress/`)

| BIP | Title | Date | Status | Summary |
|---|---|---|---|---|

### Implemented (`04-implemented/`)

| BIP | Title | Date | Landed in | Summary |
|---|---|---|---|---|
| **BIP003** | [Third](04-implemented/bip003_third.md) | 2026-01-03 | — | Third implemented. |

### Reference / Informational (`05-reference/`)

| BIP | Title | Date | Status | Summary |
|---|---|---|---|---|

### Archived (`06-archived/`)

| BIP | Title | Date | Landed in | Summary |
|---|---|---|---|---|
| **BIP004** | [Fourth](06-archived/bip004_fourth.md) | 2026-01-04 | — | Fourth archived. |

## BIP relationship graph

```mermaid
flowchart BT
    class BIP001 draft
    class BIP002 decided
    class BIP003 implemented
    class BIP004 archived

    click BIP001 "01-drafts/bip001_first.md"
    click BIP002 "02-decided/bip002_second.md"
    click BIP003 "04-implemented/bip003_third.md"
    click BIP004 "06-archived/bip004_fourth.md"
```
"""


def make_fixture(root: Path) -> None:
    design = root / "docs" / "design"
    for folder in tool.FOLDERS:
        (design / folder).mkdir(parents=True, exist_ok=True)
    (design / "README.md").write_text(SAMPLE_README, encoding="utf-8")
    (design / "01-drafts" / "bip001_first.md").write_text(
        "# BIP001: First\n\nSee [BIP002](../02-decided/bip002_second.md) and [BIP003](../04-implemented/bip003_third.md).\n",
        encoding="utf-8",
    )
    (design / "02-decided" / "bip002_second.md").write_text(
        "# BIP002: Second\n\nSee [BIP001](../01-drafts/bip001_first.md).\n",
        encoding="utf-8",
    )
    (design / "04-implemented" / "bip003_third.md").write_text(
        "# BIP003: Third\n\nSee [BIP001](../01-drafts/bip001_first.md).\n",
        encoding="utf-8",
    )
    (design / "06-archived" / "bip004_fourth.md").write_text(
        "# BIP004: Fourth\n\n> [!NOTE]\n> **Archived.** Replaced by [BIP003](../04-implemented/bip003_third.md).\n",
        encoding="utf-8",
    )
    (root / "README.md").write_text(
        "Read [BIP001](docs/design/01-drafts/bip001_first.md).\n",
        encoding="utf-8",
    )


class PhaseTest(unittest.TestCase):
    def rewrite(self, text: str, *specs: str) -> tuple[str, list[str]]:
        targets: set[tuple[str, str]] = set()
        for spec in specs:
            targets.update(tool.parse_cli_spec(spec))
        warnings: list[str] = []
        result, _ = tool.rewrite_text(text, targets, warnings, "test.md")
        return result, warnings

    def test_parse_cli_spec(self) -> None:
        self.assertEqual(tool.parse_cli_spec("BIP999-P4"), [("BIP999", "4")])
        self.assertEqual(tool.parse_cli_spec("bip999-p6a"), [("BIP999", "6a")])
        self.assertEqual(
            tool.parse_cli_spec("BIP999-P1..P3"),
            [("BIP999", "1"), ("BIP999", "2"), ("BIP999", "3")],
        )
        self.assertEqual(
            tool.parse_cli_spec("BIP999-P1-BIP999-P2"),
            [("BIP999", "1"), ("BIP999", "2")],
        )
        self.assertEqual(
            tool.parse_cli_spec("BIP999-P6a..P6b"),
            [("BIP999", "6a"), ("BIP999", "6b")],
        )
        with self.assertRaises(ValueError):
            tool.parse_cli_spec("BIP999-P3..P1")
        with self.assertRaises(ValueError):
            tool.parse_cli_spec("BIP999-P1..BIP998-P2")
        with self.assertRaises(ValueError):
            tool.parse_cli_spec("BIP999-I1")

    def test_single_and_subphase_refs(self) -> None:
        got, w = self.rewrite("See BIP999-P4 and `BIP999-P5`.", "BIP999-P4")
        self.assertEqual(got, "See BIP999-I4 and `BIP999-P5`.")
        self.assertEqual(w, [])

        got, _ = self.rewrite("BIP999-P6 vs BIP999-P6a", "BIP999-P6")
        self.assertEqual(got, "BIP999-I6 vs BIP999-P6a")

        got, _ = self.rewrite("BIP999-P6 vs BIP999-P6a", "BIP999-P6a")
        self.assertEqual(got, "BIP999-P6 vs BIP999-I6a")

    def test_full_and_abbreviated_ranges(self) -> None:
        got, _ = self.rewrite("`BIP999-P0`–`BIP999-P3`", "BIP999-P0..P3")
        self.assertEqual(got, "`BIP999-I0`–`BIP999-I3`")

        got, _ = self.rewrite("`BIP999-P0`–`P2`", "BIP999-P0..P2")
        self.assertEqual(got, "`BIP999-I0`–`I2`")

        got, _ = self.rewrite("`BIP999-P0–P2`", "BIP999-P0..P2")
        self.assertEqual(got, "`BIP999-I0–I2`")

    def test_partial_range_splits(self) -> None:
        got, _ = self.rewrite("`BIP999-P0`–`P5`", "BIP999-P0..P2")
        self.assertEqual(got, "`BIP999-I0`–`I2`, `BIP999-P3`–`P5`")

        got, _ = self.rewrite("`BIP999-P4`–`P6`", "BIP999-P4")
        self.assertEqual(got, "`BIP999-I4`, `BIP999-P5`–`P6`")

        got, _ = self.rewrite("`BIP999-P4`–`P6`", "BIP999-P5")
        self.assertEqual(got, "`BIP999-P4`, `BIP999-I5`, `BIP999-P6`")

        got, _ = self.rewrite("`BIP999-P4`–`P6`", "BIP999-P6")
        self.assertEqual(got, "`BIP999-P4`–`P5`, `BIP999-I6`")

    def test_lists_slashes_and_incremental_promotion(self) -> None:
        got, _ = self.rewrite("BIP999-P4, P5, P6", "BIP999-P4..P6")
        self.assertEqual(got, "BIP999-I4, I5, I6")

        got, _ = self.rewrite("`BIP999-P1`/`P2`", "BIP999-P1..P2")
        self.assertEqual(got, "`BIP999-I1`/`I2`")

        got, _ = self.rewrite("`BIP999-P1`–`P4`, `P6`", "BIP999-P1..P4")
        self.assertEqual(got, "`BIP999-I1`–`I4`, `BIP999-P6`")

        # Incremental promotion preserves prefix for remaining planned items.
        s = "BIP999-P4, P5, P6"
        s, _ = self.rewrite(s, "BIP999-P4")
        self.assertEqual(s, "BIP999-I4, BIP999-P5, P6")
        s, _ = self.rewrite(s, "BIP999-P5")
        self.assertEqual(s, "BIP999-I4, BIP999-I5, BIP999-P6")
        s, _ = self.rewrite(s, "BIP999-P6")
        self.assertEqual(s, "BIP999-I4, BIP999-I5, BIP999-I6")

    def test_mixed_subphase_ranges_and_non_targets(self) -> None:
        got, _ = self.rewrite(
            "`BIP999-P0a`/`P0b`–`BIP999-P3`",
            "BIP999-P0a",
            "BIP999-P0b",
            "BIP999-P1..P3",
        )
        self.assertEqual(got, "`BIP999-I0a`/`I0b`–`BIP999-I3`")

        got, _ = self.rewrite("`BIP999-P3`/`D8`/§9", "BIP999-P3")
        self.assertEqual(got, "`BIP999-I3`/`D8`/§9")

        got, _ = self.rewrite(
            "Bip999P1TestCase BIP999-P1-based `BIP998-P1`", "BIP999-P1"
        )
        self.assertEqual(got, "Bip999P1TestCase BIP999-I1-based `BIP998-P1`")

    def test_cli_end_to_end(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            doc = root / "doc.md"
            doc.write_text("Phases `BIP999-P1`–`P3` and `BIP998-P1`.\n", encoding="utf-8")

            buf = io.StringIO()
            with redirect_stdout(buf):
                rc = tool.main(["promote", "--root", str(root), "--dry-run", "BIP999-P1"])
            self.assertEqual(rc, 0)
            self.assertIn("Would update 1 file", buf.getvalue())
            self.assertEqual(
                doc.read_text(encoding="utf-8"),
                "Phases `BIP999-P1`–`P3` and `BIP998-P1`.\n",
            )

            buf = io.StringIO()
            with redirect_stdout(buf):
                rc = tool.main(["promote", "--root", str(root), "BIP999-P1"])
            self.assertEqual(rc, 0)
            self.assertEqual(
                doc.read_text(encoding="utf-8"),
                "Phases `BIP999-I1`, `BIP999-P2`–`P3` and `BIP998-P1`.\n",
            )

            buf = io.StringIO()
            with redirect_stdout(buf):
                rc = tool.main(["planned", "--root", str(root)])
            self.assertEqual(rc, 0)
            out = buf.getvalue()
            self.assertNotIn("BIP999-P1", out)
            self.assertIn("BIP999-P2", out)
            self.assertIn("BIP999-P3", out)
            self.assertIn("BIP998-P1", out)

    def test_bare_phase_hints_in_lifecycle_subfolders(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            bip_dir = root / "docs" / "design" / "03-in-progress"
            bip_dir.mkdir(parents=True)
            bip_doc = bip_dir / "bip999_demo.md"
            bip_doc.write_text("Implements BIP999-P1 (see P1 details).\n", encoding="utf-8")

            hints = tool.find_bare_phase_hints(root, {("BIP999", "1")}, {})
            self.assertEqual(len(hints), 1)
            self.assertIn("docs/design/03-in-progress/bip999_demo.md", hints[0])
            self.assertIn("P1", hints[0])

    def test_ignores_archived_bips(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            archived = root / "docs" / "design" / "06-archived" / "bip997_old.md"
            archived.parent.mkdir(parents=True)
            archived.write_text("Obsolete `BIP997-P1`–`P2`.\n", encoding="utf-8")
            active = root / "docs" / "design" / "02-decided" / "bip998_new.md"
            active.parent.mkdir(parents=True)
            active.write_text("Active `BIP998-P1`.\n", encoding="utf-8")

            buf = io.StringIO()
            with redirect_stdout(buf):
                rc = tool.main(["planned", "--root", str(root)])
            self.assertEqual(rc, 0)
            out = buf.getvalue()
            self.assertNotIn("BIP997-P1", out)
            self.assertNotIn("BIP997-P2", out)
            self.assertIn("BIP998-P1", out)


class LifecycleTest(unittest.TestCase):
    def test_check_passes_on_valid_fixture(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            make_fixture(root)
            self.assertEqual(tool.check_repo(root), [])

    def test_move_rewrites_links_readme_and_mermaid(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            make_fixture(root)

            buf = io.StringIO()
            with redirect_stdout(buf):
                rc = tool.main(["move", "--root", str(root), "BIP001", "decided"])
            self.assertEqual(rc, 0)

            moved = root / "docs" / "design" / "02-decided" / "bip001_first.md"
            self.assertTrue(moved.is_file())
            self.assertFalse((root / "docs" / "design" / "01-drafts" / "bip001_first.md").exists())

            # Inside moved BIP: link to sibling BIP002 became bare filename, BIP003 stays relative
            moved_text = moved.read_text(encoding="utf-8")
            self.assertIn("[BIP002](bip002_second.md)", moved_text)
            self.assertIn("[BIP003](../04-implemented/bip003_third.md)", moved_text)

            # Sibling BIP002 now links directly to bare bip001_first.md
            bip2_text = (root / "docs" / "design" / "02-decided" / "bip002_second.md").read_text(
                encoding="utf-8"
            )
            self.assertIn("[BIP001](bip001_first.md)", bip2_text)

            # Other BIP003 links to ../02-decided/bip001_first.md
            bip3_text = (root / "docs" / "design" / "04-implemented" / "bip003_third.md").read_text(
                encoding="utf-8"
            )
            self.assertIn("[BIP001](../02-decided/bip001_first.md)", bip3_text)

            # Top-level README updated
            self.assertIn(
                "docs/design/02-decided/bip001_first.md",
                (root / "README.md").read_text(encoding="utf-8"),
            )

            # Full --check passes after move
            self.assertEqual(tool.check_repo(root), [])

    def test_check_catches_broken_link_and_java_path(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            make_fixture(root)
            (root / "README.md").write_text(
                "Broken [BIP001](docs/design/bip001_first.md).\n", encoding="utf-8"
            )
            src = root / "Foo.java"
            src.write_text("// docs/design/01-drafts/bip001_first.md\n", encoding="utf-8")

            err = io.StringIO()
            with redirect_stderr(err):
                rc = tool.main(["check", "--root", str(root)])
            self.assertEqual(rc, 1)
            self.assertIn("broken BIP link", err.getvalue())
            self.assertIn("path-free BIP### ID", err.getvalue())

    def test_move_dry_run_writes_nothing(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            make_fixture(root)
            before = {p: p.read_bytes() for p in root.rglob("*") if p.is_file()}

            buf = io.StringIO()
            with redirect_stdout(buf):
                rc = tool.main(["move", "--root", str(root), "--dry-run", "BIP001", "02-decided"])
            self.assertEqual(rc, 0)
            self.assertIn("Would move docs/design/01-drafts/bip001_first.md", buf.getvalue())
            self.assertEqual(before, {p: p.read_bytes() for p in root.rglob("*") if p.is_file()})


class RepoFilesTest(unittest.TestCase):
    def test_git_lists_untracked_files_but_not_ignored_ones(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            subprocess.check_call(["git", "init", "-q", str(root)])
            (root / ".gitignore").write_text("/.claude\n", encoding="utf-8")
            (root / "tracked.md").write_text("tracked", encoding="utf-8")
            subprocess.check_call(["git", "-C", str(root), "add", "tracked.md"])
            (root / "untracked.md").write_text("untracked", encoding="utf-8")
            other = root / ".claude" / "worktrees" / "other" / "doc.md"
            other.parent.mkdir(parents=True)
            other.write_text("another worktree", encoding="utf-8")

            self.assertEqual(
                [p.name for p in tool.iter_repo_files(root)],
                [".gitignore", "tracked.md", "untracked.md"],
            )


class CommandLineTest(unittest.TestCase):
    def run_quietly(self, *argv: str) -> int:
        with redirect_stdout(io.StringIO()), redirect_stderr(io.StringIO()):
            return tool.main(list(argv))

    def test_invalid_arguments(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            self.assertEqual(self.run_quietly("promote", "--root", tmp, "BIP999-I1"), 2)
            self.assertEqual(self.run_quietly("move", "--root", tmp, "999", "decided"), 2)
            self.assertEqual(self.run_quietly("move", "--root", tmp, "BIP999", "nowhere"), 2)
            self.assertEqual(self.run_quietly("move", "--root", tmp, "BIP999", "decided"), 2)
        for argv in ([], ["promote"], ["move", "BIP999"]):
            with self.assertRaises(SystemExit):
                self.run_quietly(*argv)


if __name__ == "__main__":
    unittest.main()
