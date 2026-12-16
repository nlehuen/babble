"""Shared Z3 (QF_BV / QF_FP) modeling helpers for Babble BIP046-I2 verification."""

from __future__ import annotations

import time
import z3


class SmtSuite:
    """Isolated per-property Z3 verification harness with mandatory mutation checks."""

    def __init__(self, suite_name: str, default_timeout_ms: int = 15000) -> None:
        self.suite_name = suite_name
        self.default_timeout_ms = default_timeout_ms
        self.proved: list[str] = []
        self.mutations: list[str] = []
        self.failures: list[str] = []

    def check_unsat(
        self, name: str, negated_claim: z3.BoolRef, timeout_ms: int | None = None
    ) -> None:
        t0 = time.monotonic()
        s = z3.Solver()
        s.set("timeout", timeout_ms or self.default_timeout_ms)
        s.add(negated_claim)
        res = s.check()
        dt = time.monotonic() - t0
        if dt > 5.0:
            print(f"    [slow {dt:.2f}s] {self.suite_name}.{name} -> {res}")
        if res == z3.unsat:
            self.proved.append(name)
            return
        detail = str(s.model()) if res == z3.sat else f"reason={s.reason_unknown()}"
        self.failures.append(f"[{self.suite_name}] FAIL {name}: expected unsat, got {res}: {detail}")

    def check_sat_mutation(
        self, name: str, negated_buggy_claim: z3.BoolRef, timeout_ms: int | None = None
    ) -> None:
        s = z3.Solver()
        s.set("timeout", timeout_ms or self.default_timeout_ms)
        s.add(negated_buggy_claim)
        res = s.check()
        if res == z3.sat:
            self.mutations.append(name)
            return
        self.failures.append(
            f"[{self.suite_name}] FAIL mutation '{name}': expected sat counterexample, got {res}"
        )

    def summarize(self, elapsed_s: float) -> None:
        print(
            f"  {self.suite_name}: {len(self.proved)} proved, "
            f"{len(self.mutations)} mutations caught ({elapsed_s:.2f}s)"
        )
        if self.failures:
            for msg in self.failures:
                print(f"    {msg}")
            raise AssertionError(f"{self.suite_name} failed ({len(self.failures)} failures)")


def bv_min(bits: int) -> int:
    return -(1 << (bits - 1))


def bv_max(bits: int) -> int:
    return (1 << (bits - 1)) - 1


def java_shift_mask(bits: int) -> int:
    assert bits in (32, 64), f"Unsupported shift width: {bits}"
    return bits - 1


def java_shl(a: z3.BitVecRef, b: z3.BitVecRef) -> z3.BitVecRef:
    w = a.size()
    mask = z3.BitVecVal(java_shift_mask(w), w)
    return a << (b & mask)


def java_shr(a: z3.BitVecRef, b: z3.BitVecRef) -> z3.BitVecRef:
    w = a.size()
    mask = z3.BitVecVal(java_shift_mask(w), w)
    return a >> (b & mask)


def java_ushr(a: z3.BitVecRef, b: z3.BitVecRef) -> z3.BitVecRef:
    w = a.size()
    mask = z3.BitVecVal(java_shift_mask(w), w)
    return z3.LShR(a, b & mask)


def java_floor_div(a: z3.BitVecRef, b: z3.BitVecRef) -> z3.BitVecRef:
    """Exact Java Math.floorDiv on signed two's-complement BitVec(w) for b != 0."""
    q_t = a / b  # bvsdiv truncates toward zero (with MIN_VALUE / -1 == MIN_VALUE)
    r_t = z3.SRem(a, b)
    adj = z3.And((a ^ b) < 0, r_t != 0)
    return z3.If(adj, q_t - 1, q_t)


def java_floor_mod(a: z3.BitVecRef, b: z3.BitVecRef) -> z3.BitVecRef:
    """Exact Java Math.floorMod on signed two's-complement BitVec(w) for b != 0."""
    r_t = z3.SRem(a, b)
    adj = z3.And((a ^ b) < 0, r_t != 0)
    return z3.If(adj, r_t + b, r_t)


def mul_cannot_overflow(
    a_lo: z3.BitVecRef,
    a_hi: z3.BitVecRef,
    b_lo: z3.BitVecRef,
    b_hi: z3.BitVecRef,
    bits: int,
) -> z3.BoolRef:
    """Exact Z3 encoding of IntBoundsArithmetic.mulCannotOverflow over a 2*bits+2 wide ring."""
    w2 = bits * 2 + 2
    k_min = z3.BitVecVal(bv_min(bits), w2)
    k_max = z3.BitVecVal(bv_max(bits), w2)
    alo = z3.SignExt(w2 - a_lo.size(), a_lo)
    ahi = z3.SignExt(w2 - a_hi.size(), a_hi)
    blo = z3.SignExt(w2 - b_lo.size(), b_lo)
    bhi = z3.SignExt(w2 - b_hi.size(), b_hi)
    corners = [alo * blo, alo * bhi, ahi * blo, ahi * bhi]
    return z3.And(*[z3.And(p >= k_min, p <= k_max) for p in corners])


def fp_obs_eq(a: z3.FPRef, b: z3.FPRef) -> z3.BoolRef:
    """Observable Babble FP value equivalence: NaNs canonicalized, -0.0 != +0.0."""
    return z3.Or(
        z3.And(z3.fpIsNaN(a), z3.fpIsNaN(b)),
        z3.And(
            z3.fpEQ(a, b),
            z3.Implies(z3.fpIsZero(a), z3.fpIsNegative(a) == z3.fpIsNegative(b)),
        ),
    )


def fp_total_le(a: z3.FPRef, b: z3.FPRef) -> z3.BoolRef:
    """Exact Double.compare(a, b) <= 0 / Float.compare(a, b) <= 0 total order."""
    return z3.If(
        z3.fpIsNaN(b),
        z3.BoolVal(True),
        z3.If(
            z3.fpIsNaN(a),
            z3.BoolVal(False),
            z3.If(
                z3.And(z3.fpIsZero(a), z3.fpIsZero(b)),
                z3.Or(z3.fpIsNegative(a), z3.Not(z3.fpIsNegative(b))),
                z3.fpLEQ(a, b),
            ),
        ),
    )


def fp_total_lt(a: z3.FPRef, b: z3.FPRef) -> z3.BoolRef:
    return z3.Not(fp_total_le(b, a))


def fp_total_eq(a: z3.FPRef, b: z3.FPRef) -> z3.BoolRef:
    return z3.And(fp_total_le(a, b), fp_total_le(b, a))


def self_check_primitives() -> None:
    """Quick sanity check on Java floorDiv/floorMod and total_le encodings."""
    suite = SmtSuite("self_check")
    w = 8
    a, b = z3.BitVecVal(-1, w), z3.BitVecVal(2, w)
    suite.check_unsat("fdiv(-1,2)==-1", java_floor_div(a, b) != z3.BitVecVal(-1, w))
    suite.check_unsat("fmod(-1,2)==1", java_floor_mod(a, b) != z3.BitVecVal(1, w))
    c, d = z3.BitVecVal(1, w), z3.BitVecVal(-2, w)
    suite.check_unsat("fdiv(1,-2)==-1", java_floor_div(c, d) != z3.BitVecVal(-1, w))
    suite.check_unsat("fmod(1,-2)==-1", java_floor_mod(c, d) != z3.BitVecVal(-1, w))
    mn, m1 = z3.BitVecVal(-128, w), z3.BitVecVal(-1, w)
    suite.check_unsat("fdiv(MIN,-1)==MIN", java_floor_div(mn, m1) != mn)
    suite.check_unsat("fmod(MIN,-1)==0", java_floor_mod(mn, m1) != 0)

    nz = z3.fpMinusZero(z3.Float32())
    pz = z3.fpPlusZero(z3.Float32())
    nan = z3.fpNaN(z3.Float32())
    pinf = z3.fpPlusInfinity(z3.Float32())
    suite.check_unsat("total_lt(-0,+0)", z3.Not(fp_total_lt(nz, pz)))
    suite.check_unsat("total_lt(+Inf,NaN)", z3.Not(fp_total_lt(pinf, nan)))
    suite.check_unsat("obs_neq(-0,+0)", fp_obs_eq(nz, pz))
    suite.check_unsat("obs_eq(NaN,NaN)", z3.Not(fp_obs_eq(nan, nan)))
    if suite.failures:
        raise AssertionError("\n".join(suite.failures))
