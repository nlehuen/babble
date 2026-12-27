#!/usr/bin/env python3
"""Unit tests for src/tools/bip.py."""

from __future__ import annotations

import contextlib
import io
import subprocess
import tempfile
import unittest
from pathlib import Path

import bip as tool

INDEX = (
    ("Drafts", "01-drafts", "Status"),
    ("Decided", "02-decided", "Status"),
    ("In progress", "03-in-progress", "Status"),
    ("Implemented", "04-implemented", "Landed in"),
    ("Reference / Informational", "05-reference", "Status"),
    ("Archived", "06-archived", "Landed in"),
)
BANNER = "> [!NOTE]\n> **Archived.** Replaced by [BIP003](../04-implemented/bip003_third.md).\n\n"
# (BIP, folder, filename, status, index cell, body)
BIPS = (
    ("BIP001", "01-drafts", "bip001_first.md", "Draft (`BIP001-P1`–`P2`)", "Draft",
     "See [BIP002](../02-decided/bip002_second.md) and [BIP003](../04-implemented/bip003_third.md#top)."),
    ("BIP002", "02-decided", "bip002_second.md", "Decided (`BIP002-P1`–`P2`)", "Decided",
     "See [BIP001](../01-drafts/bip001_first.md)."),
    ("BIP003", "04-implemented", "bip003_third.md", "Implemented (`BIP003-I1`)", "`RM001`",
     "See [BIP001](../01-drafts/bip001_first.md)."),
    ("BIP004", "06-archived", "bip004_fourth.md", "Obsolete (`BIP004-P1`)", "—", "Old `BIP002-I1`."),
    ("BIP005", "03-in-progress", "bip005_fifth.md", "Partially implemented (`BIP005-I1`, `BIP005-P2`)",
     "Partially implemented (`BIP005-P2`)", "Text."),
)
CLASSES = {state.folder: state.mermaid_class for state in tool.STATES}


def make_fixture(root: Path) -> None:
    design = root / "docs" / "design"
    lines = ["# BIPs", "", "## BIP index", ""]
    for title, folder, column in INDEX:
        (design / folder).mkdir(parents=True)
        (design / folder / ".gitkeep").touch()
        lines += [f"### {title} (`{folder}/`)", "", f"| BIP | Title | Date | {column} | Summary |"]
        lines += ["|---|---|---|---|---|"]
        for bip_id, bip_folder, filename, _, cell, _ in BIPS:
            if bip_folder == folder:
                link = f"[Title]({folder}/{filename})"
                lines += [f"| **{bip_id}** | {link} | 2026-01-01 | {cell} | Summary. |"]
        lines += [""]
    lines += ["## BIP relationship graph", "", "```mermaid", "flowchart BT"]
    lines += [f"    class {bip_id} {CLASSES[folder]}" for bip_id, folder, *_ in BIPS]
    lines += [f'    click {bip_id} "{folder}/{name}"' for bip_id, folder, name, *_ in BIPS]
    lines += ["```", ""]
    (design / "README.md").write_text("\n".join(lines), encoding="utf-8")
    for bip_id, folder, filename, status, _, body in BIPS:
        banner = BANNER if folder == "06-archived" else ""
        (design / folder / filename).write_text(
            f"# {bip_id}: Title\n\n{banner}|  |  |\n|---|---|\n| **Status** | {status} |\n\n{body}\n",
            encoding="utf-8",
        )
    (root / "README.md").write_text(
        "Read [BIP001](docs/design/01-drafts/bip001_first.md).\n", encoding="utf-8"
    )
    (root / "Code.java").write_text("// BIP002-P1, then BIP002-P2 and BIP005-P2.\n", encoding="utf-8")


def run(root: Path, *argv: str) -> tuple[int, str]:
    """Run the tool on root and return its exit code and combined output."""
    out = io.StringIO()
    with contextlib.redirect_stdout(out), contextlib.redirect_stderr(out):
        rc = tool.main([argv[0], "--root", str(root), *argv[1:]])
    return rc, out.getvalue()


def snapshot(root: Path) -> dict[str, bytes]:
    return {str(p.relative_to(root)): p.read_bytes() for p in root.rglob("*") if p.is_file()}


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

    def test_collect_phases_expands_ranges(self) -> None:
        planned, landed = tool.collect_phases("`BIP999-P1`–`P3`, `BIP999-I5`/`I6a` BIP998-P0b–P2")
        self.assertEqual(
            planned, {("BIP999", "1"), ("BIP999", "2"), ("BIP999", "3"), ("BIP998", "0b"), ("BIP998", "2")}
        )
        self.assertEqual(landed, {("BIP999", "5"), ("BIP999", "6a")})


class RepositoryTest(unittest.TestCase):
    """Runs the commands on a small consistent repository."""

    def setUp(self) -> None:
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name).resolve()
        make_fixture(self.root)
        self.design = self.root / "docs" / "design"

    def text(self, name: str) -> str:
        return (self.root / name).read_text(encoding="utf-8")

    def replace(self, name: str, old: str, new: str) -> None:
        text = self.text(name)
        self.assertIn(old, text)
        (self.root / name).write_text(text.replace(old, new), encoding="utf-8")

    def set(self, *argv: str) -> str:
        """Run a `set` that must succeed and leave the repository consistent."""
        rc, out = run(self.root, "set", *argv)
        self.assertEqual(rc, 0, out)
        self.assertEqual(tool.check_tree(tool.Tree(self.root)), [])
        return out

    def assert_refused(self, expected: str, *argv: str) -> None:
        before = snapshot(self.root)
        rc, out = run(self.root, "set", *argv)
        self.assertNotEqual(rc, 0)
        self.assertIn(expected, out)
        self.assertEqual(snapshot(self.root), before)


class SetTest(RepositoryTest):
    def test_whole_bip_moves_with_links_index_class_and_labels(self) -> None:
        self.set("BIP001", "decided")

        moved = self.text("docs/design/02-decided/bip001_first.md")
        self.assertFalse((self.design / "01-drafts" / "bip001_first.md").exists())
        self.assertIn("| Decided (`BIP001-P1`–`P2`) |", moved)
        self.assertIn("[BIP002](bip002_second.md)", moved)
        self.assertIn("[BIP003](../04-implemented/bip003_third.md#top)", moved)
        self.assertIn("(bip001_first.md)", self.text("docs/design/02-decided/bip002_second.md"))
        self.assertIn(
            "(../02-decided/bip001_first.md)", self.text("docs/design/04-implemented/bip003_third.md")
        )
        self.assertIn("(docs/design/02-decided/bip001_first.md)", self.text("README.md"))
        readme = self.text("docs/design/README.md")
        self.assertIn("(02-decided/bip001_first.md) | 2026-01-01 | Decided |", readme)
        self.assertIn("class BIP001,BIP002 decided", readme)
        self.assertLess(readme.index("| **BIP001**"), readme.index("| **BIP002**"))

    def test_phase_takes_its_bip_along(self) -> None:
        self.set("BIP002-P1", "implemented")
        doc = self.text("docs/design/03-in-progress/bip002_second.md")
        self.assertIn("| Partially implemented (`BIP002-I1`, `BIP002-P2`) |", doc)
        self.assertEqual(self.text("Code.java"), "// BIP002-I1, then BIP002-P2 and BIP005-P2.\n")

        self.set("BIP002-P2", "BIP005-P2", "implemented")
        doc = self.text("docs/design/04-implemented/bip002_second.md")
        self.assertIn("| Implemented (`BIP002-I1`, `BIP002-I2`) |", doc)
        self.assertTrue((self.design / "04-implemented" / "bip005_fifth.md").is_file())
        self.assertEqual(self.text("Code.java"), "// BIP002-I1, then BIP002-I2 and BIP005-I2.\n")

    def test_whole_bip_implemented_promotes_its_phases(self) -> None:
        out = self.set("BIP002", "implemented")
        self.assertIn("BIP002-P2 -> BIP002-I2", out)
        self.assertEqual(self.text("Code.java"), "// BIP002-I1, then BIP002-I2 and BIP005-P2.\n")
        archived = self.text("docs/design/06-archived/bip004_fourth.md")
        self.assertIn("BIP004-P1", archived)

    def test_emptied_folder_and_mermaid_class_come_back(self) -> None:
        (self.design / "02-decided" / ".gitkeep").unlink()
        self.set("BIP002", "in-progress")
        self.assertTrue((self.design / "02-decided" / ".gitkeep").is_file())
        self.assertNotIn(" decided\n", self.text("docs/design/README.md"))
        self.set("BIP002", "decided")
        self.assertIn("class BIP002 decided", self.text("docs/design/README.md"))

    def test_archiving_needs_a_banner(self) -> None:
        self.assert_refused("missing an Archived", "BIP001", "archived")
        self.replace("docs/design/01-drafts/bip001_first.md", "|  |  |\n", f"{BANNER}|  |  |\n")
        self.set("BIP001", "archived")
        self.assert_refused("still has an Archived", "BIP001", "draft")

    def test_refusals_write_nothing(self) -> None:
        self.assert_refused("BIP005 is decided, but BIP005-I1 landed", "BIP005", "decided")
        self.assert_refused("has no planned BIP003-P# phase", "BIP003", "in-progress")
        self.assert_refused("can only be set to implemented", "BIP002-P1", "decided")
        self.assert_refused("Nothing refers to BIP002-P9", "BIP002-P9", "implemented")
        self.assert_refused("BIP004 is archived", "BIP004-P1", "implemented")
        self.assert_refused("BIP999 not found", "BIP999", "decided")
        self.assert_refused("Invalid state 'done'", "BIP001", "done")
        self.assert_refused("Invalid phase specification", "BIP002-I1", "implemented")

        self.replace("README.md", "01-drafts/", "")  # an error elsewhere blocks changes too
        self.assert_refused("broken BIP link", "BIP002", "implemented")

    def test_dry_run_and_repeat(self) -> None:
        before = snapshot(self.root)
        out = self.set("--dry-run", "--diff", "BIP002", "implemented")
        self.assertIn("+// BIP002-I1, then BIP002-I2", out)
        self.assertIn("Would change", out)
        self.assertEqual(snapshot(self.root), before)
        self.assertIn("Nothing to change.", self.set("BIP003", "implemented"))

    def test_git_moves_tracked_and_untracked_files(self) -> None:
        def git(*args: str) -> str:
            return subprocess.check_output(["git", "-C", str(self.root), *args], text=True)

        git("init", "-q")
        git("add", ".")
        git("rm", "-q", "--cached", "docs/design/01-drafts/bip001_first.md")
        self.set("BIP001", "BIP005-P2", "implemented")
        tracked = git("ls-files").splitlines()
        self.assertIn("docs/design/04-implemented/bip005_fifth.md", tracked)
        self.assertNotIn("docs/design/04-implemented/bip001_first.md", tracked)


class CheckTest(RepositoryTest):
    def assert_error(self, expected: str) -> None:
        rc, out = run(self.root, "check")
        self.assertEqual(rc, 1)
        self.assertIn(expected, out)

    def test_consistent_repository(self) -> None:
        self.assertEqual(run(self.root, "check")[0], 0)

    def test_phase_written_both_ways(self) -> None:
        (self.root / "notes.md").write_text("Landed: BIP005-I2.\n", encoding="utf-8")
        self.assert_error("BIP005-P2 (Code.java:1, ")

    def test_planned_phase_of_an_implemented_bip(self) -> None:
        (self.root / "notes.md").write_text("Later: BIP003-P7.\n", encoding="utf-8")
        self.assert_error("BIP003 is implemented, but BIP003-P7 remains: notes.md:1")

    def test_status_labels(self) -> None:
        self.replace("docs/design/02-decided/bip002_second.md", "| Decided", "| Implemented")
        self.assert_error("bip002_second.md: the Status row must start with 'Decided'")
        self.replace("docs/design/README.md", "| Partially implemented", "| In progress")
        self.assert_error("the status of BIP005 must start with 'Partially implemented'")

    def test_broken_link_and_java_path(self) -> None:
        self.replace("README.md", "01-drafts/", "")
        (self.root / "Foo.java").write_text("// docs/design/01-drafts/bip001_first.md\n", encoding="utf-8")
        self.assert_error("broken BIP link")
        self.assert_error("cite the path-free BIP### ID")

    def test_files_and_readme_entries(self) -> None:
        (self.design / "bip006_stray.md").touch()
        self.assert_error("bip006_stray.md: not in a lifecycle folder")
        self.replace("docs/design/README.md", "class BIP002 decided", "class BIP002,BIP009 draft")
        self.assert_error("Mermaid class of BIP002 is 'draft', expected 'decided'")
        self.assert_error("mentions BIP009, which does not exist")


class PlannedTest(RepositoryTest):
    def test_lists_live_phases_only(self) -> None:
        rc, out = run(self.root, "planned")
        self.assertEqual(rc, 0)
        self.assertEqual(
            [line.split()[0] for line in out.splitlines()],
            ["BIP001-P1", "BIP001-P2", "BIP002-P1", "BIP002-P2", "BIP005-P2"],
        )
        self.assertIn("Code.java", run(self.root, "planned", "--verbose")[1])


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


if __name__ == "__main__":
    unittest.main()
