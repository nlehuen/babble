#!/usr/bin/env python3
"""Dead-code inventory: methods of src/main nothing can call, and what removing them would do.

Runs ProGuard's -printusage over target/classes (static reachability from Babble's entry points),
crosses the result with the -Pbatest JaCoCo reports (target/site/jacoco-*/jacoco.xml) and
target/batest-report/uncovered.txt, and writes target/dead-code/inventory.md : per coverage scope,
the unreachable methods with their line and branch counts, and the coverage each scope would reach
without them.

Run from the repository root, after `mvn -q verify -Pbatest` :

  python3 .agents/skills/batest-coverage/scripts/dead_code.py

Kept as entry points : the three main methods, the embedding API (BabbleScriptEngine's public and
protected members), the ModuleCompiler service, the axiom stubs (read by name), enum values /
valueOf, every member whose name is a string literal in src/main (the JVM bytecode emitters name runtime
methods by string, reflection looks members up by name) and every class a literal names, with its
constructors, the SamInvoker.invokeN methods Faces looks up by a computed name, and the @TestOnly
members. Dropped as noise : fields (mostly inlined constants), private utility constructors,
record accessors (nested code reads record fields directly) and the generated parser. Methods a
spec executes anyway are reported apart : an entry point ProGuard can't see (a name computed at
run time).
"""

import collections
import glob
import json
import os
import re
import subprocess
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

PROGUARD = "com.guardsquare:proguard-base:7.6.1"
OUT = Path("target/dead-code")
M2_REPOS = (
    [Path(os.environ["M2_REPO"])]
    if "M2_REPO" in os.environ
    else [Path(".m2/repository"), Path.home() / ".m2/repository"]
)


def find_m2_file(rel):
    for repo in M2_REPOS:
        candidate = repo / rel
        if candidate.is_file():
            return candidate
    return None


def die(message):
    print(message, file=sys.stderr)
    sys.exit(2)


def proguard_classpath():
    """ProGuard and its dependencies, fetched into the local Maven repository if needed."""
    pom_rel = "com/guardsquare/proguard-base/7.6.1/proguard-base-7.6.1.pom"
    pom = find_m2_file(pom_rel)
    if pom is None:
        subprocess.run(
            ["mvn", "-B", "-q", "dependency:get", f"-Dartifact={PROGUARD}"], check=True
        )
        pom = find_m2_file(pom_rel)
        if pom is None:
            die(f"ProGuard POM not found after dependency:get: {pom_rel}")
    main_jar = find_m2_file("com/guardsquare/proguard-base/7.6.1/proguard-base-7.6.1.jar")
    if main_jar is None:
        die("ProGuard JAR not found in local Maven repository")
    jars = [main_jar]
    deps = re.findall(
        r"<groupId>([^<]+)</groupId>\s*<artifactId>([^<]+)</artifactId>\s*<version>([^<]+)</version>",
        pom.read_text(),
    )
    for group, artifact, version in deps:
        if artifact == "proguard-base":
            continue
        jar = find_m2_file(f"{group.replace('.', '/')}/{artifact}/{version}/{artifact}-{version}.jar")
        if jar is not None:
            jars.append(jar)
    return os.pathsep.join(str(j) for j in jars)


PROD_MODULES = [
    "babble-runtime",
    "babble-core",
    "babble-backend-jvm",
    "babble-backend-wasm",
    "babble-cli",
    "babble-crib",
]


def write_config(root):
    idents, classes = set(), set()
    for mod in PROD_MODULES:
        for f in glob.glob(f"{mod}/src/main/java/**/*.java", recursive=True):
            for lit in re.findall(r'"((?:[^"\\]|\\.)*)"', open(f, encoding="utf-8").read()):
                if re.fullmatch(r"[A-Za-z_$][\w$]*", lit):
                    idents.add(lit)
                for q in re.findall(r"org[./]babblelang[./][\w./$]+", lit):
                    q = q.replace("/", ".").rstrip(".;")
                    if re.fullmatch(r"[\w.$]+", q) and q[-1].isalnum():
                        classes.add(q)
    settings = subprocess.run(
        ["java", "-XshowSettings:properties", "-version"], capture_output=True, text=True
    ).stderr
    m = re.search(r"java\.home = (.+)", settings)
    jmods = Path(m.group(1).strip() if m else os.environ.get("JAVA_HOME", "")) / "jmods"
    if not jmods.is_dir():
        die(f"No jmods directory in this JDK ({jmods}): ProGuard needs the JDK's classes")
    injars = [f"-injars {root}/{mod}/target/classes(!module-info.class)" for mod in PROD_MODULES]
    lib_jars = sorted({
        j
        for mod in ("babble-cli", "babble-crib")
        for j in glob.glob(f"{root}/{mod}/target/lib/*.jar")
        if not os.path.basename(j).startswith("babble-")
    })
    rules = injars + [
        f"-libraryjars {jmods}(!**.jar;!module-info.class)",
        f"-libraryjars {os.pathsep.join(lib_jars)}",
        "-dontobfuscate",
        "-dontoptimize",
        "-dontpreverify",
        "-ignorewarnings",
        "-dontnote",
        f"-printusage {root}/{OUT}/usage.txt",
        "-keep class org.babblelang.Main { public static void main(java.lang.String[]); }",
        "-keep class org.babblelang.runtime.jvm.Launcher { public static void main(java.lang.String[]); public static ** open(...); public static ** loadModule(...); }",
        "-keep class org.babblelang.crib.CribMain { public static void main(java.lang.String[]); }",
        "-keep class org.babblelang.crib.CribWorkerMain { public static void main(java.lang.String[]); }",
        "-keep class org.babblelang.backend.jvm.FileModuleCompiler { <init>(); }",
        "-keep class * implements org.babblelang.compiler.JvmScriptBackend { <init>(); *; }",
        "-keep class * implements org.babblelang.compiler.AotBackend { <init>(); *; }",
        "-keep class * implements org.babblelang.engine.SelfHostedEngineBackend { <init>(); *; }",
        "-keep class org.babblelang.axioms.** { *; }",
        # The embedding API: ProGuard follows what BabbleScriptEngine reaches.
        "-keep public class org.babblelang.engine.BabbleScriptEngine { public protected *; }",
        # Members only tests call, marked so: ArchitectureBoundaryTestCase checks the mark.
        "-keepclassmembers class org.babblelang.** { @org.babblelang.common.TestOnly *; }",
        # Names computed at run time: Faces looks SamInvoker.invoke0..16 up as "invoke" + arity.
        "-keepclassmembers class org.babblelang.runtime.jvm.Faces$SamInvoker { java.lang.Object invoke*(...); }",
        "-keepclassmembers enum * { public static **[] values(); public static ** valueOf(java.lang.String); }",
    ]
    # A class named by a literal is an owner in generated bytecode: NEW and <init> included.
    rules += [f"-keep class {c} {{ <init>(...); }}" for c in sorted(classes)]
    rules += [
        f"-keepclassmembers class org.babblelang.** {{ *** {i}(...); *** {i}; }}"
        for i in sorted(idents)
    ]
    (OUT / "babble.pro").write_text("\n".join(rules) + "\n")
    return len(idents), len(classes)


def unused_methods():
    """ProGuard usage: 'class:' lines, then '    [a:b:]signature' lines for its members."""
    out, cls = [], None
    for line in (OUT / "usage.txt").read_text().splitlines():
        if not line.startswith(" "):
            cls = line.rstrip(":")
            continue
        m = re.match(r"\s+(\d+):(\d+):(.*)$", line)
        if not m:
            continue  # a field
        sig = m.group(3).strip()
        nm = re.search(r"([\w$<>]+)\(([^)]*)\)$", sig)
        if nm:
            out.append(
                {"class": cls, "sig": sig, "name": nm.group(1), "lo": int(m.group(1)), "hi": int(m.group(2))}
            )
    return out


def jacoco_methods():
    """JaCoCo method counters unioned over the reports, by (class, name): [(first line, counts)]."""
    reports = glob.glob("babble-tests/target/site/jacoco-*/jacoco.xml")
    if not reports:
        die("No babble-tests/target/site/jacoco-*/jacoco.xml: run `mvn -q verify -Pbatest` first")
    merged = {}
    for rep in reports:
        for c in ET.parse(rep).iter("class"):
            cname = c.get("name").replace("/", ".")
            for m in c.findall("method"):
                cnt = {k.get("type"): (int(k.get("missed")), int(k.get("covered"))) for k in m.findall("counter")}
                ln, br = cnt.get("LINE", (0, 0)), cnt.get("BRANCH", (0, 0))
                key = (cname, m.get("name"), int(m.get("line") or 0))
                prev = merged.get(key, (0, 0, 0))
                merged[key] = (max(prev[0], sum(ln)), max(prev[1], ln[1]), max(prev[2], sum(br)))
    by_method = collections.defaultdict(list)
    for (c, n, line), counts in merged.items():
        by_method[(c, n)].append((line, counts))
    return by_method


def scopes():
    """Class to gated scope, and each scope's totals, from uncovered.txt's headers."""
    scope_of, totals, cur = {}, {}, None
    header = re.compile(
        r"^# SCOPE: (.+?) — branches [\d.]+% \((\d+)/(\d+), \d+ missed\), lines [\d.]+% \((\d+)/(\d+)"
    )
    for line in Path("babble-tests/target/batest-report/uncovered.txt").read_text().splitlines():
        m = header.match(line)
        if m:
            cur = m.group(1)
            totals[cur] = tuple(int(m.group(i)) for i in range(2, 6))
            continue
        m = re.match(r"^=== #\d+ (\S+) \[\w+\]", line)
        if m:
            scope_of[m.group(1)] = cur
    return scope_of, totals


SOURCES = {}


def source(cls):
    rel = cls.split("$")[0].replace(".", "/") + ".java"
    if rel not in SOURCES:
        found = ("", "")
        for mod in PROD_MODULES:
            candidate = f"{mod}/src/main/java/{rel}"
            if Path(candidate).is_file():
                found = (candidate, Path(candidate).read_text(encoding="utf-8"))
                break
        SOURCES[rel] = found
    return SOURCES[rel]


def is_record_accessor(row):
    simple = row["class"].split(".")[-1].split("$")[-1]
    m = re.search(r"record\s+" + re.escape(simple) + r"\s*(?:<[^>]*>)?\s*\(([^)]*)\)", source(row["class"])[1], re.S)
    if not m or not row["sig"].endswith(row["name"] + "()"):
        return False
    names, depth, cur = set(), 0, ""
    for ch in m.group(1) + ",":
        depth += {"<": 1, ">": -1}.get(ch, 0)
        if ch == "," and depth == 0:
            if cur.split():
                names.add(cur.split()[-1])
            cur = ""
        else:
            cur += ch
    return row["name"] in names


def short(sig):
    return re.sub(r"org\.babblelang\.[\w.]*\.", "", re.sub(r"java\.(lang|util)\.", "", sig))


def main():
    if not all(Path(f"{mod}/target/classes").is_dir() for mod in PROD_MODULES):
        die("Missing module target/classes: build first (`mvn -B -q install -DskipTests`)")
    OUT.mkdir(parents=True, exist_ok=True)
    names, classes = write_config(Path.cwd())
    subprocess.run(
        ["java", "-cp", proguard_classpath(), "proguard.ProGuard", f"@{OUT}/babble.pro", "-outjars", f"{OUT}/out.jar"],
        check=True,
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
    )
    jac, (scope_of, totals) = jacoco_methods(), scopes()
    tests = "\n".join(
        p.read_text(errors="replace")
        for p in Path(".").glob("babble-*/src/test/java/**/*.java")
    )
    rows, executed = [], []
    for row in unused_methods():
        simple = row["class"].split(".")[-1].split("$")[-1]
        if row["class"].startswith("org.babblelang.parser."):
            continue
        if row["name"].startswith("lambda$"):
            continue  # a lambda body: it goes with the method that encloses it
        # ProGuard names a constructor after its class, a nested class's Outer$Inner.
        constructor = row["name"].split("$")[-1] == simple
        name = simple if constructor else row["name"]
        if constructor and row["sig"].startswith("private") and row["lo"] == row["hi"]:
            continue  # a private utility-class constructor
        if is_record_accessor(row):
            continue
        cands = jac.get((row["class"], "<init>" if constructor else row["name"]), [])
        hit = [c for l, c in cands if row["lo"] <= l <= row["hi"]] or [c for l, c in cands if abs(l - row["lo"]) <= 3]
        lines, covered, branches = hit[0] if hit else (row["hi"] - row["lo"] + 1, 0, 0)
        row.update(
            scope=scope_of.get(row["class"].split("$")[0], "Excluded"),
            lines=lines,
            branches=branches,
            tests=bool(re.search(r"(?<![\w$])" + re.escape(name) + r"\s*\(", tests)),
        )
        (executed if covered else rows).append(row)
    json.dump(rows, open(OUT / "inventory.json", "w"), indent=1)

    gated = [r for r in rows if r["scope"] != "Excluded"]
    agg = collections.defaultdict(lambda: [0, 0, 0])
    for r in gated:
        a = agg[r["scope"]]
        a[0] += 1
        a[1] += r["lines"]
        a[2] += r["branches"]
    md = [
        "# Dead-code inventory\n",
        f"Methods of `src/main` unreachable from Babble's entry points (ProGuard `-printusage`, {names} member names and {classes} classes kept as named by string literals), crossed with the `-Pbatest` JaCoCo reports. Written by `.agents/skills/batest-coverage/scripts/dead_code.py`.\n",
        "`tests` marks a method `src/test/java` mentions: removing it may need a test change, or it is API kept for tests on purpose. The embedding API (`BabbleScriptEngine`'s public members) is an entry point, so neither it nor what it reaches is listed.\n",
        "## Effect on the coverage gate\n",
        "| Scope | Methods | Lines | Branches | Lines now → after | Branches now → after |",
        "|---|---|---|---|---|---|",
    ]
    for s, (n, ln, br) in sorted(agg.items(), key=lambda kv: -kv[1][1]):
        bc, b, lc, l = totals[s]
        md.append(f"| {s} | {n} | {ln} | {br} | {100 * lc / l:.1f}% → {100 * lc / (l - ln):.1f}% | {100 * bc / b:.1f}% → {100 * bc / (b - br):.1f}% |")
    if executed:
        md += ["\n## Unused for ProGuard, but executed by specs\n", "Entry points ProGuard can't see (names computed at run time): not dead.\n"]
        md += [f"- `{r['class'].replace('org.babblelang.', '')}` `{short(r['sig'])}`" for r in executed]
    for title, group in [(s, [r for r in gated if r["scope"] == s]) for s in sorted(agg, key=lambda s: -agg[s][1])] + [
        ("Excluded from the gate", [r for r in rows if r["scope"] == "Excluded"])
    ]:
        md += [f"\n## {title}\n", "| Method | Lines | Branches | Tests |", "|---|---|---|---|"]
        for r in sorted(group, key=lambda r: (r["class"], r["lo"])):
            path = source(r["class"])[0]
            md.append(
                f"| `{r['class'].replace('org.babblelang.', '')}` `{short(r['sig'])}` ([L{r['lo']}](../../{path}#L{r['lo']})) | {r['lines']} | {r['branches']} | {'tests' if r['tests'] else ''} |"
            )
    (OUT / "inventory.md").write_text("\n".join(md) + "\n")

    print(f"{len(gated)} unreachable methods in gated scopes, {len(rows) - len(gated)} outside them ; {len(executed)} executed anyway")
    for s, (n, ln, br) in sorted(agg.items(), key=lambda kv: -kv[1][1]):
        bc, b, lc, l = totals[s]
        print(f"  {s:<28} {n:>4} methods {ln:>5} lines  lines {100 * lc / l:5.1f}% -> {100 * lc / (l - ln):5.1f}%  branches {100 * bc / b:5.1f}% -> {100 * bc / (b - br):5.1f}%")
    print(f"Inventory: {OUT}/inventory.md")


if __name__ == "__main__":
    main()
