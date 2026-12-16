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

# 1. Static check: forbid sorry, admit, native_decide, or custom axiom/unsafe declarations.
if grep -rnE '\b(sorry|admit|native_decide)\b|^\s*(axiom|unsafe)\b' BabbleFormal BabbleFormal.lean; then
    echo "error: forbidden sorry/admit/native_decide/axiom/unsafe token found in formal/" >&2
    exit 1
fi

# 2. Build all Lean 4 proofs with zero errors.
lake build

# 3. Mechanical kernel axiom audit: inspect every constant in BabbleFormal + #print axioms.
if ! AUDIT_OUT="$(lake env lean BabbleFormal/Audit.lean 2>&1)"; then
    echo "$AUDIT_OUT" >&2
    echo "error: Lean kernel audit failed" >&2
    exit 1
fi
echo "$AUDIT_OUT"

if echo "$AUDIT_OUT" | grep -qE 'sorryAx|ofReduceBool|trustCompiler|error:'; then
    echo "error: axiom audit failed (forbidden kernel axiom or Lean error detected)" >&2
    exit 1
fi

if ! echo "$AUDIT_OUT" | grep -q 'KERNEL_AXIOM_AUDIT_OK:'; then
    echo "error: exhaustive kernel environment audit did not complete" >&2
    exit 1
fi

BAD_AXIOMS="$(echo "$AUDIT_OUT" | grep 'depends on axioms:' | sed -E 's/.*\[(.*)\].*/\1/' | tr ',' '\n' | tr -d ' ' | grep -vE '^(propext|Quot\.sound|Classical\.choice)$' || true)"
if [ -n "$BAD_AXIOMS" ]; then
    echo "error: unexpected non-standard axioms detected: $BAD_AXIOMS" >&2
    exit 1
fi

# 4. Babble Core reference interpreter (BIP046-P3) against the .batest.md specifications, and
#    Featherweight Babble against Babble Core on the cases they share (--featherweight), whose
#    translations the verified type checker must accept (--min-typed). The counts are ratchets
#    (BIP067-D8) kept in babble-tests/src/test/engine-support.properties, beside the floors of the
#    other engines: raise them when the core or the translation grows, never lower them.
FLOORS=../babble-tests/src/test/engine-support.properties
floor() {
    local value
    value="$(grep -E "^$1=" "$FLOORS" | cut -d= -f2 | tr -d '[:space:]')"
    if [ -z "$value" ]; then
        echo "error: $1 missing from $FLOORS" >&2
        exit 1
    fi
    echo "$value"
}
MIN_PASS="$(floor pass.interpreter-lean)"
MIN_AGREE="$(floor pass.verifier-lean)"
MIN_TYPED="$(floor typed.verifier-lean)"
./.lake/build/bin/babble-core --batest --min-pass "$MIN_PASS" \
    --featherweight --min-agree "$MIN_AGREE" --min-typed "$MIN_TYPED" ../babble-tests/src/test/batest

# 5. Z3 SMT (QF_BV / QF_FP) rule, AlgebraicVerifier, and IntBounds verification (BIP046-P2).
if command -v python3 >/dev/null 2>&1 && python3 -c "import z3" >/dev/null 2>&1; then
    python3 smt/verify_smt.py
elif command -v uv >/dev/null 2>&1; then
    uv run --no-project --with z3-solver==5.5.0 python3 smt/verify_smt.py
else
    echo "error: python3 with 'z3' module (or 'uv' for z3-solver==5.5.0) is required to run smt/verify_smt.py" >&2
    exit 1
fi

echo "BabbleFormal Lean 4 verification passed with zero sorry and zero custom axioms."
echo "Babble Core agrees with every .batest.md case it runs."
echo "Featherweight Babble agrees with Babble Core on every case the translation accepts."
echo "BabbleFormal Z3 SMT verification (rewrites, AlgebraicVerifier, IntBounds) passed."

