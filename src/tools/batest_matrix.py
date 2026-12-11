#!/usr/bin/env python3
"""Expand src/tools/batest_engines.json into the BIP067 engine matrix (BIP067-D7).

Prints `matrix=<json>` (one include entry per engine shard) and `engines=<id,...>` (every engine
the gate expects records from), in the key=value form of $GITHUB_OUTPUT.
"""
import json
import pathlib
import sys

table = json.loads((pathlib.Path(__file__).parent / "batest_engines.json").read_text())
include = []
engines = []
for engine in table["engines"]:
    engines.append(engine["id"])
    engines.extend(engine.get("also", []))
    for shard in range(engine["shards"]):
        include.append({
            "engine": engine["id"],
            "kind": engine["kind"],
            "shard": shard,
            "shards": engine["shards"],
            "execution": engine.get("execution", ""),
            "agent": engine.get("agent", ""),
        })
if len(set(engines)) != len(engines):
    sys.exit("duplicate engine in batest_engines.json")
print("matrix=" + json.dumps({"include": include}, separators=(",", ":")))
print("engines=" + ",".join(engines))
