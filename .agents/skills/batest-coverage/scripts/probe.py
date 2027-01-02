#!/usr/bin/env python3
r"""Run a .batest.md draft through -crib with BIP041 coverage probes.

Posts FILE to POST /crib with one probe= per PROBE, prints the crib's text report (case verdicts per
mode, then one line per probe), and exits 0 only when every case passes, every probe is fully
credited (true, or "all" for a branch) and the draft fits the commit budgets.

  probe.py draft.batest.md org.babblelang.opt.HirPurity:840 org.babblelang.opt.HirPurity:812:br
  grep -oE 'org\.babblelang\.opt\.HirPurity:[0-9]+(:br)?' target/batest-report/uncovered.txt \
      | head -5 | xargs probe.py draft.batest.md
  probe.py --start ...        # start a crib from target/ first if none answers
  probe.py --recycle ...      # recycle the workers first: always after rebuilding Babble
  probe.py --confirm ...      # recheck misses on a fresh worker (cache-miss paths)
  probe.py --baseline 'babble-tests/src/test/batest/**' ...  # exact branch credit vs suite baseline

Exit status : 0 done, 1 not yet (a case fails, a probe isn't covered, nothing newly credited, or
the draft is over budget), 2 the crib or the request failed.
"""

import argparse
import glob
import json
import os
import re
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

DEFAULT_URL = os.environ.get("CRIB_URL", "http://127.0.0.1:7331")


def die(message):
    print(message, file=sys.stderr)
    sys.exit(2)


def request(url, data=None, timeout=120):
    req = urllib.request.Request(url, data=data, method="POST" if data is not None else "GET")
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return resp.status, resp.read().decode("utf-8")


def health(base):
    try:
        status, body = request(base + "/health", timeout=3)
        return json.loads(body) if status == 200 else None
    except (urllib.error.URLError, OSError, ValueError):
        return None


def default_workers():
    cpus = os.cpu_count() or 2
    return min(4, max(1, cpus // 4))


def start_crib(base, workers=None):
    port = urllib.parse.urlparse(base).port or 7331
    worker_count = workers if workers and workers > 0 else default_workers()
    jars = sorted(glob.glob("babble-crib/target/babble-crib-*-SNAPSHOT.jar"))
    if not jars:
        die("No babble-crib/target/babble-crib-*-SNAPSHOT.jar: run `mvn -B -q install -DskipTests` first")
    os.makedirs("target", exist_ok=True)
    log = open("target/crib.log", "a", encoding="utf-8")
    # The test classes hold the org.babblelang.tests fixtures (JavaClassDemo, ProbeFixture) specs
    # may import: a plain -jar crib would leave them unresolved.
    classpath = os.pathsep.join([
        jars[0],
        "babble-tests/target/test-classes",
        os.path.join("babble-crib", "target", "lib", "*"),
    ])
    subprocess.Popen(
        [
            "java",
            "-cp",
            classpath,
            "org.babblelang.crib.CribMain",
            "--port",
            str(port),
            "--workers",
            str(worker_count),
            "--root",
            os.getcwd(),
        ],
        stdout=log,
        stderr=subprocess.STDOUT,
        start_new_session=True,
    )
    for _ in range(120):
        if health(base):
            print(
                f"Started a crib on {base} with {worker_count} worker(s) (log: target/crib.log)",
                file=sys.stderr,
            )
            return
        time.sleep(0.5)
    die(f"The crib didn't answer on {base} within 60 s (see target/crib.log)")


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawTextHelpFormatter)
    ap.add_argument("file", help=".batest.md draft")
    ap.add_argument("probes", nargs="*", help="Class:line, File.java:line, Class::method, Class:line:br")
    ap.add_argument("--url", default=DEFAULT_URL, help=f"crib base URL (default {DEFAULT_URL})")
    ap.add_argument("--modes", default="interpret,O0,O1,O2")
    ap.add_argument("--filter", help="BatestFilter selector: @case-name, #N or :line")
    ap.add_argument("--timeout", type=int, help="per-(case, mode) timeout in ms")
    ap.add_argument("--confirm", action="store_true", help="probeConfirm=fresh")
    ap.add_argument("--baseline", help="probeBaseline=<glob> relative to the crib's --root")
    ap.add_argument("--portable", action="store_true", help="forcePortable=true (pure-Babble std/*.ba)")
    ap.add_argument("--start", action="store_true", help="start a crib if none answers")
    ap.add_argument("--workers", type=int, help="worker JVM count when starting a crib (default: auto 1..4)")
    ap.add_argument("--recycle", action="store_true", help="POST /recycle first")
    ap.add_argument("--json", action="store_true", help="print the JSON answer instead of text")
    args = ap.parse_args()

    base = args.url.rstrip("/")
    info = health(base)
    if info is None:
        if not args.start:
            die(f"No crib on {base}: start one with --start or `java -jar babble-crib/target/babble-crib-*.jar`")
        start_crib(base, workers=args.workers)
        info = health(base)
    if args.probes and not info.get("probesAvailable", False):
        die("This crib can't probe (started with --no-probes, or no jdk.jdi / jdk.jdwp.agent)")
    if info.get("root"):
        crib_root = os.path.realpath(info["root"])
        cwd_real = os.path.realpath(os.getcwd())
        if crib_root != cwd_real:
            die(
                f"Refusing to use crib on {base}: its --root is {crib_root}, "
                f"but current directory is {cwd_real}. Pass a dedicated port via "
                f"--url http://127.0.0.1:<port> (or CRIB_URL) with --start."
            )
    if args.recycle:
        request(base + "/recycle", data=b"")

    query = [("modes", args.modes), ("format", "json" if args.json else "text")]
    query += [("probe", p) for p in args.probes]
    if args.baseline:
        query.append(("probeBaseline", args.baseline))
    if args.filter:
        query.append(("filter", args.filter))
    if args.timeout:
        query.append(("timeout", str(args.timeout)))
    if args.confirm:
        query.append(("probeConfirm", "fresh"))
    if args.portable:
        query.append(("forcePortable", "true"))
    url = base + "/crib?" + urllib.parse.urlencode(query)
    with open(args.file, "rb") as f:
        body = f.read()
    http_timeout = 300 if args.baseline else 120
    try:
        status, text = request(url, data=body, timeout=http_timeout)
    except urllib.error.HTTPError as e:
        print(e.read().decode("utf-8", "replace"), end="")
        sys.exit(2)
    print(text, end="" if text.endswith("\n") else "\n")
    if status != 200:
        sys.exit(2)

    if args.json:
        answer = json.loads(text)
        report = answer.get("summary", {})
        total_probes = report.get("probes", 0)
        newly_credited = report.get("probesCredited", 0)
        partial = report.get("probesPartial", 0)
        not_covered = report.get("probesNotCovered", 0)
        probes_ok = (
            total_probes == 0
            or (not_covered == 0 and partial == 0 and newly_credited > 0)
        )
        done = (
            answer.get("ok")
            and not answer.get("probesFailed", False)
            and probes_ok
            and answer.get("commitReady", True)
        )
        sys.exit(0 if done else 1)
    passed = text.startswith("CRIB PASS")
    header = re.search(
        r"^PROBES: (\d+)/(\d+) credited \((\d+) partial(?:, (\d+) already covered)?, (\d+) not covered\)",
        text,
        re.M,
    )
    if header is None:
        credited = True
    else:
        newly_credited = int(header.group(1))
        total_probes = int(header.group(2))
        partial = int(header.group(3))
        not_covered = int(header.group(5))
        credited = (
            total_probes == 0
            or (not_covered == 0 and partial == 0 and newly_credited > 0)
        )
    ready = "NOT COMMIT READY" not in text and "PROBES FAILED" not in text
    sys.exit(0 if passed and credited and ready else 1)


if __name__ == "__main__":
    main()
