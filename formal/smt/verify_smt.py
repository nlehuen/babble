"""Top-level Z3 SMT verification runner for Babble BIP046-I2.

Executes all isolated QF_BV / QF_FP / QF_NIA rule & mutation self-test suites:
  1. self_check_primitives  - sanity checks on Java floorDiv/floorMod and IEEE-754 total_le
  2. verify_rewrites        - AlgebraicRules, BitwiseRules, ConversionRules, ProvenConvert, VerifierRules
  3. verify_algebraic_verifier - AlgebraicVerifier Sign/RelVal rules
  4. verify_int_bounds      - IntBounds & IntBoundsArithmetic transfer functions
"""

from __future__ import annotations

import pathlib
import sys
import time

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))

from smt_common import self_check_primitives
import verify_algebraic_verifier
import verify_int_bounds
import verify_rewrites
import verify_tensor_rules


def main() -> int:
    t0 = time.monotonic()
    print("Running BabbleFormal Z3 SMT verification suite (BIP046-I2)...")
    self_check_primitives()
    s1 = verify_rewrites.run()
    s2 = verify_algebraic_verifier.run()
    s3 = verify_int_bounds.run()
    s4 = verify_tensor_rules.run()
    total_proved = len(s1.proved) + len(s2.proved) + len(s3.proved) + len(s4.proved)
    total_mut = len(s1.mutations) + len(s2.mutations) + len(s3.mutations) + len(s4.mutations)
    print(
        f"Z3_SMT_AUDIT_OK: {total_proved} rules verified, "
        f"{total_mut} negative mutations rejected in {time.monotonic() - t0:.2f}s"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
