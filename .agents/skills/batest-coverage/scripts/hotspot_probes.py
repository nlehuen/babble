#!/usr/bin/env python3
"""Turn -Pbatest coverage hotspots into BIP041 probe locations.

Reads target/batest-report/uncovered.txt (written by `mvn -q verify -Pbatest`) and prints one
probe per missed line (`Class:line`) or partially covered branch line (`Class:line:br`), with the
report's tag and source text, ready for probe.py.

Examples:
  hotspot_probes.py --list                      # classes with missed lines, by scope and rank
  hotspot_probes.py HirPurity                   # every missed / partial line of a class
  hotspot_probes.py HirPurity --kind br --limit 5
  hotspot_probes.py --scope OPTIMIZER --limit 10
  hotspot_probes.py HirPurity --specs           # bare specs, space-separated, for probe.py
"""

import argparse
import re
import signal
import sys
from pathlib import Path

HEADER = re.compile(r"^=== #(\d+) (\S+) \[(\w+)\] missedBr=(\d+).*missedLn=(\d+)")
LINE = re.compile(r"^\s+L(\d+)\s+\[(MISS\s*|BR \d+/\d+)\]\s?(.*)$")


def parse(report):
    """Yields (rank, class, scope, missedBr, missedLn, [(line, tag, text)])."""
    current = None
    for raw in report.read_text(encoding="utf-8").splitlines():
        header = HEADER.match(raw)
        if header:
            if current:
                yield current
            rank, cls, scope, br, ln = header.groups()
            current = (int(rank), cls, scope, int(br), int(ln), [])
            continue
        line = LINE.match(raw)
        if line and current:
            current[5].append((int(line.group(1)), line.group(2).strip(), line.group(3).strip()))
    if current:
        yield current


def matches(cls, wanted):
    if not wanted:
        return True
    return any(cls == w or cls.endswith("." + w) or cls.endswith("$" + w) for w in wanted)


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawTextHelpFormatter)
    ap.add_argument("classes", nargs="*", help="simple or qualified class names (default: all)")
    ap.add_argument("--report", default="target/batest-report/uncovered.txt")
    ap.add_argument("--scope", help="report scope name, e.g. OPTIMIZER, COMPILER, FRONT_END")
    ap.add_argument("--kind", choices=["miss", "br", "all"], default="all")
    ap.add_argument("--limit", type=int, default=0, help="at most N probes (0 : no limit)")
    ap.add_argument("--list", action="store_true", help="list classes instead of probes")
    ap.add_argument("--specs", action="store_true", help="print bare specs, space-separated")
    args = ap.parse_args()

    report = Path(args.report)
    if not report.is_file():
        sys.exit(f"No {report} : run `mvn -q verify -Pbatest` first (see SKILL.md, step 1)")

    sections = [
        s
        for s in parse(report)
        if matches(s[1], args.classes) and (not args.scope or s[2] == args.scope.upper())
    ]
    if args.list:
        for rank, cls, scope, br, ln, _ in sections:
            print(f"{scope:<14} #{rank:<3} {cls}  missedBr={br} missedLn={ln}")
        return

    out = []
    for _, cls, _, _, _, lines in sections:
        for number, tag, text in lines:
            if tag.startswith("MISS") and args.kind in ("miss", "all"):
                out.append((f"{cls}:{number}", tag, text))
            elif tag.startswith("BR") and args.kind in ("br", "all"):
                out.append((f"{cls}:{number}:br", tag, text))
    if args.limit > 0:
        out = out[: args.limit]
    if not out:
        sys.exit("No matching hotspot lines (check the class name, --scope or --kind)")
    if args.specs:
        print(" ".join(spec for spec, _, _ in out))
    else:
        for spec, tag, text in out:
            print(f"{spec:<60} [{tag}] {text}")


if __name__ == "__main__":
    signal.signal(signal.SIGPIPE, signal.SIG_DFL)
    main()
