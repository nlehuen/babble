#!/usr/bin/env bash
# Differential tests of the Lean 4 Babble Core interpreter (BIP046-P3).
#
#   ./core-difftest.sh                 compare `babble-core` with the blessed goldens
#   ./core-difftest.sh --java [MODES]  also run the Java CLI live in MODES (comma-separated:
#                                      interpret,O0,O1,O2; default all) and compare every mode
#   ./core-difftest.sh --bless         regenerate the goldens from the Java interpreter
#   ./core-difftest.sh [...] FILE.ba   restrict to the given programs
#
# A transcript is the program's standard output, followed by `#error: <message>` when it ends
# with an uncaught exception (the Java CLI's `error[E06xx]: <message>`). `--java` and `--bless`
# need the CLI jar (`mvn -q package -DskipTests -pl babble-cli -am`, or BABBLE_CLI_JAR).
set -euo pipefail

cd "$(dirname "$0")"
ROOT="$(cd .. && pwd)"
CORPUS="tests/core"
JAR="${BABBLE_CLI_JAR:-$ROOT/babble-cli/target/babble-cli-1.0-SNAPSHOT.jar}"

if ! command -v lake >/dev/null 2>&1 && [ -x "$HOME/.elan/bin/lake" ]; then
    export PATH="$HOME/.elan/bin:$PATH"
fi

mode="golden"
java_modes="interpret,O0,O1,O2"
files=()
while [ $# -gt 0 ]; do
    case "$1" in
        --bless) mode="bless" ;;
        --java)
            mode="java"
            if [ $# -gt 1 ] && [[ "$2" != --* && "$2" != *.ba ]]; then
                java_modes="$2"
                shift
            fi
            ;;
        *.ba) files+=("$1") ;;
        *) echo "usage: $0 [--bless | --java [MODES]] [FILE.ba...]" >&2; exit 64 ;;
    esac
    shift
done
if [ ${#files[@]} -eq 0 ]; then
    files=("$CORPUS"/*.ba)
fi

lake build babble-core >/dev/null
LEAN_BIN="$(pwd)/.lake/build/bin/babble-core"

tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

# Transcript of the Java CLI in one mode; fails if the front end rejects the program.
java_transcript() {
    local file="$1" jmode="$2" props
    case "$jmode" in
        interpret) props=(-Dbabble.mode=interpret) ;;
        O0 | O1 | O2) props=(-Dbabble.mode=compile "-Dbabble.opt=${jmode#O}") ;;
        *) echo "unknown mode $jmode" >&2; return 2 ;;
    esac
    local status=0
    java "${props[@]}" -Dbabble.color=never -jar "$JAR" "$file" >"$tmp/out" 2>"$tmp/err" || status=$?
    cat "$tmp/out"
    if [ "$status" -ne 0 ]; then
        local line
        line="$(grep -m1 -E '^error\[E[0-9]+\]: ' "$tmp/err" || true)"
        if [[ "$line" =~ ^error\[E06[0-9][0-9]\]:\ (.*)$ ]]; then
            if [ -s "$tmp/out" ] && [ "$(tail -c1 "$tmp/out" | od -An -c | tr -d ' ')" != '\n' ]; then
                echo
            fi
            echo "#error: ${BASH_REMATCH[1]}"
        else
            echo "#java: rejected or crashed (exit $status): ${line:-$(head -1 "$tmp/err")}"
        fi
    fi
}

if [ "$mode" != "golden" ] && [ ! -f "$JAR" ]; then
    echo "error: Babble CLI jar not found at $JAR" >&2
    echo "build it with: mvn -q package -DskipTests -Dspotless.check.skip=true -pl babble-cli -am" >&2
    exit 1
fi

pass=0
fail=0
for f in "${files[@]}"; do
    name="${f%.ba}"
    expected="$name.expected"
    case "$mode" in
        bless)
            java_transcript "$f" interpret >"$expected"
            if grep -q '^#java:' "$expected"; then
                echo "FAIL $f: $(grep '^#java:' "$expected")"
                fail=$((fail + 1))
            else
                echo "blessed $expected"
                pass=$((pass + 1))
            fi
            continue
            ;;
    esac
    "$LEAN_BIN" --transcript "$f" >"$tmp/lean"
    ok=1
    if [ "$mode" = "golden" ]; then
        if ! diff -u --label "$expected" --label "babble-core $f" "$expected" "$tmp/lean" >"$tmp/diff"; then
            ok=0
            echo "FAIL $f (golden)"
            cat "$tmp/diff"
        fi
    else
        IFS=',' read -r -a modes <<<"$java_modes"
        for m in "${modes[@]}"; do
            java_transcript "$f" "$m" >"$tmp/java"
            if ! diff -u --label "java $m $f" --label "babble-core $f" "$tmp/java" "$tmp/lean" >"$tmp/diff"; then
                ok=0
                echo "FAIL $f (java $m)"
                cat "$tmp/diff"
            fi
        done
    fi
    if [ "$ok" -eq 1 ]; then
        pass=$((pass + 1))
    else
        fail=$((fail + 1))
    fi
done

echo "babble-core differential tests: $pass passed, $fail failed ($mode)"
[ "$fail" -eq 0 ]
