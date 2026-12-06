#!/usr/bin/env python3
"""Unit tests for src/tools/move_bip.py."""

from __future__ import annotations

import io
import tempfile
import unittest
from contextlib import redirect_stderr, redirect_stdout
from pathlib import Path

import move_bip as tool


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


class MoveBipTest(unittest.TestCase):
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
                rc = tool.main(["--root", str(root), "BIP001", "decided"])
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
                rc = tool.main(["--root", str(root), "--check"])
            self.assertEqual(rc, 1)
            self.assertIn("broken BIP link", err.getvalue())
            self.assertIn("path-free BIP### ID", err.getvalue())


if __name__ == "__main__":
    unittest.main()
