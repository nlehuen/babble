#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")"

if ! command -v lake >/dev/null 2>&1; then
    if [ -x "$HOME/.elan/bin/lake" ]; then
        export PATH="$HOME/.elan/bin:$PATH"
    else
        echo "error: Lean 4 'lake' not found in PATH or ~/.elan/bin" >&2
        exit 1
    fi
fi

# 1. Static check: forbid sorry, admit, or custom axiom declarations.
if grep -rnE '\b(sorry|admit)\b|^\s*axiom\b' BabbleFormal BabbleFormal.lean; then
    echo "error: forbidden sorry/admit/axiom found in formal/" >&2
    exit 1
fi

# 2. Build all Lean 4 proofs with zero errors.
lake build

# 3. Mechanical axiom audit: only standard Lean kernel axioms permitted.
AUDIT_OUT="$(lake env lean BabbleFormal/Audit.lean 2>&1)"
echo "$AUDIT_OUT"

if echo "$AUDIT_OUT" | grep -qE 'sorryAx|error:'; then
    echo "error: axiom audit failed (sorryAx or Lean error detected)" >&2
    exit 1
fi

BAD_AXIOMS="$(echo "$AUDIT_OUT" | grep 'depends on axioms:' | sed -E 's/.*\[(.*)\].*/\1/' | tr ',' '\n' | tr -d ' ' | grep -vE '^(propext|Quot\.sound|Classical\.choice)$' || true)"
if [ -n "$BAD_AXIOMS" ]; then
    echo "error: unexpected non-standard axioms detected: $BAD_AXIOMS" >&2
    exit 1
fi

echo "BabbleFormal Lean 4 verification passed with zero sorry and zero custom axioms."
