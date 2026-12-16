"""Z3 verification of IntBounds.java and IntBoundsArithmetic.java (BIP047 / BIP064-I2).

Verifies set-abstraction soundness across discrete widths (byte, short, char, int, long):
  - QF_LIA (mathematical integers) for 1- and 2-interval lattice ops, wraparound,
    convert, add, sub, negate, abs, floorDiv/floorMod concrete divisors, and evalCmp/refineLeft
  - QF_BV for BV8 symbolic floorDiv/floorMod/discreteRange/oddMul and BV32/BV64 bitwise & shifts
"""

from __future__ import annotations

import time
import z3

from smt_common import (
    SmtSuite,
    bv_max,
    bv_min,
    java_floor_div,
    java_floor_mod,
    java_shl,
    java_shr,
    java_ushr,
)


DISCRETE_KINDS = (
    ("byte", -128, 127, 8, False),
    ("short", -32768, 32767, 16, False),
    ("char", 0, 65535, 16, True),
    ("int", bv_min(32), bv_max(32), 32, False),
    ("long", bv_min(64), bv_max(64), 64, False),
)


def _wrap_int(v: z3.ArithRef, bits: int, unsigned: bool) -> z3.ArithRef:
    ring = 1 << bits
    if unsigned:
        return v % ring
    half = 1 << (bits - 1)
    return ((v + half) % ring) - half


def _int_in_kind(x: z3.ArithRef, kmin: int, kmax: int) -> z3.BoolRef:
    return z3.And(x >= kmin, x <= kmax)


def _fdiv_int_const(a: z3.ArithRef, bv: int) -> z3.ArithRef:
    """Exact floored quotient of a by non-zero integer constant bv in QF_LIA."""
    assert bv != 0
    if bv > 0:
        return a / bv
    c = -bv
    return (-a) / c


def _fmod_int_const(a: z3.ArithRef, bv: int) -> z3.ArithRef:
    """Exact floored remainder of a by non-zero integer constant bv in QF_LIA."""
    assert bv != 0
    if bv > 0:
        return a % bv
    c = -bv
    return -((-a) % c)


def _interval2_vars(prefix: str, kmin: int, kmax: int):
    has2 = z3.Bool(f"{prefix}_has2")
    l0, u0, l1, u1 = z3.Ints(f"{prefix}_l0 {prefix}_u0 {prefix}_l1 {prefix}_u1")
    wf = z3.If(
        has2,
        z3.And(kmin <= l0, l0 <= u0, u0 + 2 <= l1, l1 <= u1, u1 <= kmax),
        z3.And(kmin <= l0, l0 <= u0, u0 <= kmax),
    )
    mn = l0
    mx = z3.If(has2, u1, u0)

    def mem(x: z3.ArithRef) -> z3.BoolRef:
        return z3.If(
            has2,
            z3.Or(z3.And(l0 <= x, x <= u0), z3.And(l1 <= x, x <= u1)),
            z3.And(l0 <= x, x <= u0),
        )

    return has2, l0, u0, l1, u1, wf, mn, mx, mem


def verify_lattice_ops(suite: SmtSuite) -> None:
    # Verify over exact integer coordinates bounded within LONG [kmin, kmax] (QF_LIA)
    kmin, kmax = bv_min(64), bv_max(64)
    a_h2, al0, au0, al1, au1, a_wf, a_min, a_max, a_mem = _interval2_vars("a", kmin, kmax)
    b_h2, bl0, bu0, bl1, bu1, b_wf, _, _, b_mem = _interval2_vars("b", kmin, kmax)
    x, rlo, rhi = z3.Ints("x rlo rhi")

    # 1. intersectsRange soundness on 2-interval IntBounds
    intersects = z3.And(
        rlo <= rhi,
        rhi >= a_min,
        rlo <= a_max,
        z3.If(
            a_h2,
            z3.Or(
                z3.And(rlo <= au0, rhi >= al0),
                z3.And(rlo <= au1, rhi >= al1),
            ),
            z3.BoolVal(True),
        ),
    )
    suite.check_unsat(
        "lattice_intersects_range_sound",
        z3.And(a_wf, a_mem(x), rlo <= x, x <= rhi, z3.Not(intersects)),
    )
    suite.check_unsat(
        "lattice_intersects_range_empty",
        z3.And(a_wf, a_mem(x), rlo <= x, x <= rhi, rlo > rhi),
    )

    # 2. meet correctness (exact intersection) for 1-interval and 2-interval a, b (up to 4 pieces)
    pairs_a = [(al0, au0, z3.BoolVal(True)), (al1, au1, a_h2)]
    pairs_b = [(bl0, bu0, z3.BoolVal(True)), (bl1, bu1, b_h2)]
    meet_pieces = []
    for (alo, ahi, av), (blo, bhi, bv) in ((pa, pb) for pa in pairs_a for pb in pairs_b):
        mlo = z3.If(alo >= blo, alo, blo)
        mhi = z3.If(ahi <= bhi, ahi, bhi)
        meet_pieces.append(z3.And(av, bv, mlo <= mhi, mlo <= x, x <= mhi))
    meet_mem = z3.Or(*meet_pieces)
    suite.check_unsat(
        "lattice_meet_exact",
        z3.And(a_wf, b_wf, z3.And(a_mem(x), b_mem(x)) != meet_mem),
    )

    # 3. excludingRange on 2-interval IntBounds (exact complement outside [rlo, rhi])
    excl_pieces = []
    for lo, hi, v in pairs_a:
        out_unchanged = z3.And(z3.Or(rhi < lo, rlo > hi), lo <= x, x <= hi)
        left_part = z3.And(z3.Not(z3.Or(rhi < lo, rlo > hi)), lo < rlo, lo <= x, x <= rlo - 1)
        right_part = z3.And(z3.Not(z3.Or(rhi < lo, rlo > hi)), hi > rhi, rhi + 1 <= x, x <= hi)
        excl_pieces.append(z3.And(v, z3.Or(out_unchanged, left_part, right_part)))
    excl_mem = z3.Or(*excl_pieces)
    suite.check_unsat(
        "lattice_excluding_range_exact",
        z3.And(
            a_wf,
            a_mem(x),
            z3.Or(rlo > rhi, x < rlo, x > rhi),
            z3.Not(excl_mem),
        ),
    )

    # 4. widen threshold soundness (contains both prev and next, preserves gap when disjoint from next)
    thresholds = [bv_min(64), bv_min(32), -1, 0, 1, bv_max(32), bv_max(64)]
    for kname, dmin, dmax, _, _ in DISCRETE_KINDS:

        def next_lower(t: z3.ArithRef, _dmin=dmin, _dmax=dmax) -> z3.ArithRef:
            best = z3.IntVal(_dmin)
            for th in thresholds:
                if _dmin <= th <= _dmax:
                    best = z3.If(z3.And(th <= t, th > best), th, best)
            return best

        def next_upper(t: z3.ArithRef, _dmin=dmin, _dmax=dmax) -> z3.ArithRef:
            best = z3.IntVal(_dmax)
            for th in thresholds:
                if _dmin <= th <= _dmax:
                    best = z3.If(z3.And(th >= t, th < best), th, best)
            return best

        p_h2, pl0, pu0, pl1, pu1, p_wf, p_min, p_max, p_mem = _interval2_vars(
            f"wp_{kname}", dmin, dmax
        )
        n_h2, nl0, nu0, nl1, nu1, n_wf, n_min, n_max, n_mem = _interval2_vars(
            f"wn_{kname}", dmin, dmax
        )
        new_min = z3.If(n_min < p_min, next_lower(n_min), p_min)
        new_max = z3.If(n_max > p_max, next_upper(n_max), p_max)
        glo, ghi = pu0 + 1, pl1 - 1
        next_hits_gap = z3.And(
            n_max >= glo,
            n_min <= ghi,
            z3.If(
                n_h2,
                z3.Or(z3.And(glo <= nu0, ghi >= nl0), z3.And(glo <= nu1, ghi >= nl1)),
                z3.BoolVal(True),
            ),
        )
        gap_kept = z3.And(p_h2, z3.Not(next_hits_gap))
        in_widen = z3.And(
            new_min <= x,
            x <= new_max,
            z3.Implies(gap_kept, z3.Or(x < glo, x > ghi)),
        )
        suite.check_unsat(
            f"lattice_widen_sound_{kname}",
            z3.And(p_wf, n_wf, z3.Or(p_mem(x), n_mem(x)), z3.Not(in_widen)),
        )


def verify_wrap_and_arithmetic(suite: SmtSuite) -> None:
    def in_pair_wrap(p_lo, p_hi, target, kmin: int, kmax: int, bits: int, unsigned: bool):
        ring = 1 << bits
        sp = p_hi - p_lo + 1
        wl = _wrap_int(p_lo, bits, unsigned)
        wh = _wrap_int(p_hi, bits, unsigned)
        return z3.If(
            sp >= ring,
            _int_in_kind(target, kmin, kmax),
            z3.If(
                wl <= wh,
                z3.And(wl <= target, target <= wh),
                z3.Or(
                    z3.And(kmin <= target, target <= wh),
                    z3.And(wl <= target, target <= kmax),
                ),
            ),
        )

    # 1. appendWrappedRange, convert, add, sub, negate across all 5 discrete widths (QF_LIA)
    for kname, kmin, kmax, bits, unsigned in DISCRETE_KINDS:
        lo, hi, v = z3.Ints(f"wlo_{kname} whi_{kname} wv_{kname}")
        wv = _wrap_int(v, bits, unsigned)
        suite.check_unsat(
            f"append_wrapped_range_{kname}",
            z3.And(lo <= hi, lo <= v, v <= hi, z3.Not(in_pair_wrap(lo, hi, wv, kmin, kmax, bits, unsigned))),
        )

        # 2. convert(A, *, toKind) across 2-interval A in LONG bounds
        h2, al0, au0, al1, au1, awf, _, _, amem = _interval2_vars(
            f"cv_{kname}", bv_min(64), bv_max(64)
        )
        xc = z3.Int(f"xc_{kname}")
        wxc = _wrap_int(xc, bits, unsigned)
        cv_sound = z3.If(
            h2,
            z3.Or(
                in_pair_wrap(al0, au0, wxc, kmin, kmax, bits, unsigned),
                in_pair_wrap(al1, au1, wxc, kmin, kmax, bits, unsigned),
            ),
            in_pair_wrap(al0, au0, wxc, kmin, kmax, bits, unsigned),
        )
        suite.check_unsat(
            f"bounds_convert_{kname}",
            z3.And(awf, amem(xc), z3.Not(cv_sound)),
        )

        # 3. add, sub, negate over 1-interval pairs
        alo, ahi, blo, bhi, xa, yb = z3.Ints(
            f"add_alo_{kname} add_ahi_{kname} add_blo_{kname} add_bhi_{kname} xa_{kname} yb_{kname}"
        )
        op_bounds = z3.And(
            bv_min(64) <= alo,
            alo <= ahi,
            ahi <= bv_max(64),
            bv_min(64) <= blo,
            blo <= bhi,
            bhi <= bv_max(64),
            alo <= xa,
            xa <= ahi,
            blo <= yb,
            yb <= bhi,
        )
        suite.check_unsat(
            f"bounds_add_{kname}",
            z3.And(
                op_bounds,
                z3.Not(in_pair_wrap(alo + blo, ahi + bhi, _wrap_int(xa + yb, bits, unsigned), kmin, kmax, bits, unsigned)),
            ),
        )
        suite.check_unsat(
            f"bounds_sub_{kname}",
            z3.And(
                op_bounds,
                z3.Not(in_pair_wrap(alo - bhi, ahi - blo, _wrap_int(xa - yb, bits, unsigned), kmin, kmax, bits, unsigned)),
            ),
        )
        suite.check_unsat(
            f"bounds_negate_{kname}",
            z3.And(
                bv_min(64) <= alo,
                alo <= ahi,
                ahi <= bv_max(64),
                alo <= xa,
                xa <= ahi,
                z3.Not(in_pair_wrap(-ahi, -alo, _wrap_int(-xa, bits, unsigned), kmin, kmax, bits, unsigned)),
            ),
        )

    # 4. Exact IntBoundsArithmetic.abs for INT and LONG
    for kname, bits in (("int", 32), ("long", 64)):
        kmin, kmax = bv_min(bits), bv_max(bits)
        lo, hi, xa = z3.Ints(f"abs_lo_{kname} abs_hi_{kname} abs_x_{kname}")
        wabs_x = _wrap_int(z3.If(xa < 0, -xa, xa), bits, False)
        in_abs = z3.If(
            lo >= 0,
            z3.And(lo <= wabs_x, wabs_x <= hi),
            z3.If(
                hi <= 0,
                z3.If(
                    lo > kmin,
                    z3.And(-hi <= wabs_x, wabs_x <= -lo),
                    z3.Or(
                        wabs_x == kmin,
                        z3.And(hi > kmin, -hi <= wabs_x, wabs_x <= kmax),
                    ),
                ),
                z3.If(
                    lo > kmin,
                    z3.And(0 <= wabs_x, wabs_x <= z3.If(-lo >= hi, -lo, hi)),
                    z3.Or(wabs_x == kmin, z3.And(0 <= wabs_x, wabs_x <= kmax)),
                ),
            ),
        )
        suite.check_unsat(
            f"bounds_abs_{kname}",
            z3.And(kmin <= lo, lo <= hi, hi <= kmax, lo <= xa, xa <= hi, z3.Not(in_abs)),
        )


def verify_mul_bijection_and_div_mod(suite: SmtSuite) -> None:
    # 1. Odd multiplication singleton-hole preservation across BV8 (symbolic c) and BV32/BV64
    for bits, odd_cs in (
        (8, None),
        (32, (3, -3, 7, -1, 1234567)),
        (64, (3, -3, 7, -1, 1234567)),
    ):
        if odd_cs is None:
            x, h, c = z3.BitVecs("x h c", bits)
            suite.check_unsat(
                "odd_mul_bijection_bv8",
                z3.And((c & 1) == 1, x != h, (x * c) == (h * c)),
            )
        else:
            x, h = z3.BitVecs(f"omx_{bits} omh_{bits}", bits)
            for cv in odd_cs:
                c = z3.BitVecVal(cv, bits)
                suite.check_unsat(
                    f"odd_mul_bijection_bv{bits}_c{cv}",
                    z3.And(x != h, (x * c) == (h * c)),
                )

    ex, eh = z3.BitVecs("ex eh", 32)
    suite.check_sat_mutation(
        "even_mul_hole_collision",
        z3.And(ex != eh, (ex * 2) == (eh * 2)),
    )

    # 2. floorDivSinglePos and floorDivSingleNeg on symbolic BV8
    alo, ahi, blo, bhi, xa, yb = z3.BitVecs("fd_alo fd_ahi fd_blo fd_bhi fd_x fd_y", 8)
    qs_pos = [
        java_floor_div(alo, blo),
        java_floor_div(alo, bhi),
        java_floor_div(ahi, blo),
        java_floor_div(ahi, bhi),
    ]
    q_min_pos, q_max_pos = qs_pos[0], qs_pos[0]
    for q in qs_pos[1:]:
        q_min_pos = z3.If(q < q_min_pos, q, q_min_pos)
        q_max_pos = z3.If(q > q_max_pos, q, q_max_pos)
    q_act = java_floor_div(xa, yb)
    suite.check_unsat(
        "floor_div_single_pos_bv8",
        z3.And(
            alo <= ahi,
            1 <= blo,
            blo <= bhi,
            alo <= xa,
            xa <= ahi,
            blo <= yb,
            yb <= bhi,
            z3.Or(q_act < q_min_pos, q_act > q_max_pos),
        ),
    )

    kmin8 = z3.BitVecVal(-128, 8)
    apts = [alo, z3.If(z3.And(alo == kmin8, ahi > kmin8), kmin8 + 1, alo), ahi]
    bpts = [blo, z3.If(z3.And(bhi == -1, blo < -1), z3.BitVecVal(-2, 8), blo), bhi]
    qs_neg = [java_floor_div(ap, bp) for ap in apts for bp in bpts]
    q_min_neg, q_max_neg = qs_neg[0], qs_neg[0]
    for q in qs_neg[1:]:
        q_min_neg = z3.If(q < q_min_neg, q, q_min_neg)
        q_max_neg = z3.If(q > q_max_neg, q, q_max_neg)
    suite.check_unsat(
        "floor_div_single_neg_bv8",
        z3.And(
            alo <= ahi,
            blo <= bhi,
            bhi <= -1,
            alo <= xa,
            xa <= ahi,
            blo <= yb,
            yb <= bhi,
            z3.Or(q_act < q_min_neg, q_act > q_max_neg),
        ),
        timeout_ms=30000,
    )

    # MUTATION: omitting -2 from bpts makes floorDivSingleNeg UNSOUND (-128 // -2 == 64 vs -128 // -1 == -128)
    qs_buggy = [java_floor_div(ap, bp) for ap in apts for bp in (blo, bhi)]
    qm_lo, qm_hi = qs_buggy[0], qs_buggy[0]
    for q in qs_buggy[1:]:
        qm_lo = z3.If(q < qm_lo, q, qm_lo)
        qm_hi = z3.If(q > qm_hi, q, qm_hi)
    suite.check_sat_mutation(
        "floor_div_neg_without_minus2_unsound",
        z3.And(
            alo <= ahi,
            blo <= bhi,
            bhi <= -1,
            alo <= xa,
            xa <= ahi,
            blo <= yb,
            yb <= bhi,
            z3.Or(q_act < qm_lo, q_act > qm_hi),
        ),
    )

    # 3. Full-width INT and LONG floorDiv & floorMod (QF_LIA) with concrete non-zero divisors
    for bits in (32, 64):
        kmin, kmax = bv_min(bits), bv_max(bits)
        ilo, ihi, ix, q_raw, r_raw = z3.Ints(f"fdl_lo_{bits} fdl_hi_{bits} fdl_x_{bits} qraw_{bits} rraw_{bits}")
        for bv in (1, 2, 7, 10, 16, -1, -2, -7, -10):
            r_bounds = z3.And(0 <= r_raw, r_raw < bv) if bv > 0 else z3.And(bv < r_raw, r_raw <= 0)
            q_wrap = _wrap_int(q_raw, bits, False)
            r_wrap = _wrap_int(r_raw, bits, False)
            wf_x = z3.And(
                kmin <= ilo,
                ilo <= ihi,
                ihi <= kmax,
                ilo <= ix,
                ix <= ihi,
                ix == bv * q_raw + r_raw,
                r_bounds,
            )
            if bv > 0:
                ql = _wrap_int(_fdiv_int_const(ilo, bv), bits, False)
                qh = _wrap_int(_fdiv_int_const(ihi, bv), bits, False)
                suite.check_unsat(
                    f"floor_div_pos_i{bits}_d{bv}",
                    z3.And(wf_x, z3.Or(q_wrap < ql, q_wrap > qh)),
                )
            else:
                # Special negative-divisor corners {ilo, kmin+1, ihi} at fixed divisor bv
                pts = [ilo, z3.If(z3.And(ilo == kmin, ihi > kmin), kmin + 1, ilo), ihi]
                qcs = [_wrap_int(_fdiv_int_const(p, bv), bits, False) for p in pts]
                qlo = z3.If(qcs[0] <= qcs[1], z3.If(qcs[0] <= qcs[2], qcs[0], qcs[2]), z3.If(qcs[1] <= qcs[2], qcs[1], qcs[2]))
                qhi = z3.If(qcs[0] >= qcs[1], z3.If(qcs[0] >= qcs[2], qcs[0], qcs[2]), z3.If(qcs[1] >= qcs[2], qcs[1], qcs[2]))
                suite.check_unsat(
                    f"floor_div_neg_i{bits}_d{bv}",
                    z3.And(wf_x, z3.Or(q_wrap < qlo, q_wrap > qhi)),
                )

            if bv in (2, 7, 10, 16):
                qlo_raw = _fdiv_int_const(ilo, bv)
                qhi_raw = _fdiv_int_const(ihi, bv)
                rlo = _fmod_int_const(ilo, bv)
                rhi = _fmod_int_const(ihi, bv)
                in_mod = z3.If(
                    z3.And(ilo >= 0, ihi < bv),
                    z3.And(ilo <= r_wrap, r_wrap <= ihi),
                    z3.If(
                        qlo_raw == qhi_raw,
                        z3.And(rlo <= r_wrap, r_wrap <= rhi),
                        z3.If(
                            qhi_raw == qlo_raw + 1,
                            z3.Or(z3.And(0 <= r_wrap, r_wrap <= rhi), z3.And(rlo <= r_wrap, r_wrap <= bv - 1)),
                            z3.And(0 <= r_wrap, r_wrap <= bv - 1),
                        ),
                    ),
                )
                suite.check_unsat(
                    f"floor_mod_const_i{bits}_m{bv}",
                    z3.And(wf_x, z3.Not(in_mod)),
                )

    # 4. Exact symbolic BV8 appendFloorModPair
    r_act = java_floor_mod(xa, yb)
    in_mod8 = z3.If(
        blo >= 1,
        z3.If(
            z3.And(alo >= 0, ahi < blo),
            z3.And(alo <= r_act, r_act <= ahi),
            z3.If(
                blo == bhi,
                z3.If(
                    java_floor_div(alo, blo) == java_floor_div(ahi, blo),
                    z3.And(java_floor_mod(alo, blo) <= r_act, r_act <= java_floor_mod(ahi, blo)),
                    z3.If(
                        java_floor_div(ahi, blo) == java_floor_div(alo, blo) + 1,
                        z3.Or(
                            z3.And(0 <= r_act, r_act <= java_floor_mod(ahi, blo)),
                            z3.And(java_floor_mod(alo, blo) <= r_act, r_act <= blo - 1),
                        ),
                        z3.And(0 <= r_act, r_act <= blo - 1),
                    ),
                ),
                z3.And(0 <= r_act, r_act <= z3.If(alo >= 0, z3.If(ahi <= bhi - 1, ahi, bhi - 1), bhi - 1)),
            ),
        ),
        z3.If(
            z3.And(ahi <= 0, alo > bhi),
            z3.And(alo <= r_act, r_act <= ahi),
            z3.And(z3.If(ahi <= 0, z3.If(alo >= blo + 1, alo, blo + 1), blo + 1) <= r_act, r_act <= 0),
        ),
    )
    suite.check_unsat(
        "floor_mod_pair_bv8_pos",
        z3.And(
            alo <= ahi,
            1 <= blo,
            blo <= bhi,
            alo <= xa,
            xa <= ahi,
            blo <= yb,
            yb <= bhi,
            z3.Not(in_mod8),
        ),
        timeout_ms=30000,
    )
    suite.check_unsat(
        "floor_mod_pair_bv8_neg",
        z3.And(
            alo <= ahi,
            blo <= bhi,
            bhi <= -1,
            alo <= xa,
            xa <= ahi,
            blo <= yb,
            yb <= bhi,
            z3.Not(in_mod8),
        ),
        timeout_ms=30000,
    )


def verify_discrete_ranges_and_bitwise_and_cmp(suite: SmtSuite) -> None:
    # 1. forDiscreteRange unsigned bridge + QF_LIA progression theorems
    a8, eff8, s8, k8 = z3.BitVecs("rng_a_8 rng_eff_8 rng_s_8 rng_k_8", 8)
    last8 = eff8 - z3.URem(eff8 - a8, s8)
    ax8, ex8, sx8, lx8 = (z3.SignExt(10, v) for v in (a8, eff8, s8, last8))
    val8 = ax8 + z3.ZeroExt(10, k8) * sx8
    suite.check_unsat(
        "discrete_range_last_bv8",
        z3.And(a8 <= eff8, s8 > 0, val8 <= ex8, z3.Or(val8 < ax8, val8 > lx8)),
    )
    suite.check_unsat(
        "discrete_range_zero_not_in_prog_bv8",
        z3.And(a8 < 0, s8 > 0, z3.URem(-a8, s8) != 0, val8 == 0),
    )

    # Exact BV64 unsigned-subtraction & negation bridge for Long.remainderUnsigned
    a64, eff64 = z3.BitVecs("rng_a_64 rng_eff_64", 64)
    suite.check_unsat(
        "discrete_range_udiff_bridge_bv64",
        z3.And(a64 <= eff64, z3.ZeroExt(2, eff64 - a64) != z3.SignExt(2, eff64) - z3.SignExt(2, a64)),
    )
    suite.check_unsat(
        "discrete_range_neg_start_bridge_bv64",
        z3.And(a64 < 0, z3.ZeroExt(2, -a64) != -z3.SignExt(2, a64)),
    )
    # Full 64-bit LONG QF_LIA progression theorems
    ra, reff, rk = z3.Ints("ra reff rk")
    lmin64, lmax64 = bv_min(64), bv_max(64)
    for sv in (1, 2, 3, 7, 100, 1 << 62, lmax64):
        last64 = reff - ((reff - ra) % sv)
        val64 = ra + rk * sv
        suite.check_unsat(
            f"discrete_range_last_i64_s{sv}",
            z3.And(
                lmin64 <= ra,
                ra <= reff,
                reff <= lmax64,
                rk >= 0,
                val64 <= reff,
                z3.Or(val64 < ra, val64 > last64),
            ),
        )
        suite.check_unsat(
            f"discrete_range_znip_i64_s{sv}",
            z3.And(
                lmin64 <= ra,
                ra < 0,
                rk >= 0,
                ((-ra) % sv) != 0,
                val64 == 0,
            ),
        )

    # 2. Bitwise & shift transfers (IntBoundsArithmetic L728-934) on INT (32) and LONG (64)
    for bits in (32, 64):
        tag = f"bv{bits}"
        alo, ahi, blo, bhi, xa, yb = z3.BitVecs(
            f"bw_alo_{bits} bw_ahi_{bits} bw_blo_{bits} bw_bhi_{bits} bw_x_{bits} bw_y_{bits}",
            bits,
        )
        in_ab = z3.And(alo <= ahi, blo <= bhi, alo <= xa, xa <= ahi, blo <= yb, yb <= bhi)

        suite.check_unsat(
            f"bw_bitnot_{tag}",
            z3.And(alo <= ahi, alo <= xa, xa <= ahi, z3.Or((~xa) < (~ahi), (~xa) > (~alo))),
        )

        and_hi = z3.If(
            z3.And(alo >= 0, blo >= 0),
            z3.If(ahi <= bhi, ahi, bhi),
            z3.If(alo >= 0, ahi, bhi),
        )
        suite.check_unsat(
            f"bw_bitand_nonneg_{tag}",
            z3.And(in_ab, z3.Or(alo >= 0, blo >= 0), z3.Or((xa & yb) < 0, (xa & yb) > and_hi)),
        )

        fill = ahi | bhi
        shift_pows = (1, 2, 4, 8, 16) if bits == 32 else (1, 2, 4, 8, 16, 32)
        for sp in shift_pows:
            fill = fill | z3.LShR(fill, sp)
        or_lo = z3.If(alo >= blo, alo, blo)
        suite.check_unsat(
            f"bw_bitor_nonneg_{tag}",
            z3.And(in_ab, alo >= 0, blo >= 0, z3.Or((xa | yb) < or_lo, (xa | yb) > fill)),
        )
        suite.check_unsat(
            f"bw_bitxor_nonneg_{tag}",
            z3.And(in_ab, alo >= 0, blo >= 0, z3.Or((xa ^ yb) < 0, (xa ^ yb) > fill)),
        )

        mask = z3.BitVecVal(bits - 1, bits)
        w2 = bits + 32 if bits == 32 else 128
        for sv in (0, 1, 2, 7, bits - 1):
            sh = z3.BitVecVal(sv, bits)
            sl_lo = z3.SignExt(w2 - bits, alo) << sv
            sl_hi = z3.SignExt(w2 - bits, ahi) << sv
            no_ovf = z3.And(sl_lo >= bv_min(bits), sl_hi <= bv_max(bits))
            res_shl = java_shl(xa, sh)
            suite.check_unsat(
                f"bw_shl_{tag}_s{sv}",
                z3.And(
                    alo <= ahi,
                    alo <= xa,
                    xa <= ahi,
                    no_ovf,
                    z3.Or(res_shl < (alo << sv), res_shl > (ahi << sv)),
                ),
            )

        s_const = z3.BitVec(f"shrc_{bits}", bits)
        sc = s_const & mask
        suite.check_unsat(
            f"bw_shr_const_{tag}",
            z3.And(
                alo <= ahi,
                alo <= xa,
                xa <= ahi,
                z3.Or(java_shr(xa, s_const) < (alo >> sc), java_shr(xa, s_const) > (ahi >> sc)),
            ),
        )
        suite.check_unsat(
            f"bw_shr_nonneg_{tag}",
            z3.And(in_ab, alo >= 0, z3.Or(java_shr(xa, yb) < 0, java_shr(xa, yb) > ahi)),
        )

        u_pos = z3.And(z3.LShR(alo, sc) <= java_ushr(xa, s_const), java_ushr(xa, s_const) <= z3.LShR(ahi, sc))
        u_cross = z3.Or(
            z3.And(0 <= java_ushr(xa, s_const), java_ushr(xa, s_const) <= z3.LShR(ahi, sc)),
            z3.And(
                z3.LShR(alo, sc) <= java_ushr(xa, s_const),
                java_ushr(xa, s_const) <= z3.LShR(z3.BitVecVal(-1, bits), sc),
            ),
        )
        suite.check_unsat(
            f"bw_ushr_const_{tag}",
            z3.And(
                alo <= ahi,
                alo <= xa,
                xa <= ahi,
                sc != 0,
                z3.Not(z3.If(z3.Or(alo >= 0, ahi < 0), u_pos, u_cross)),
            ),
        )
        suite.check_unsat(
            f"bw_ushr_nonzero_shift_{tag}",
            z3.And(
                in_ab,
                blo >= 1,
                bhi <= bits - 1,
                z3.Or(java_ushr(xa, yb) < 0, java_ushr(xa, yb) > bv_max(bits)),
            ),
        )

    malo, mahi, mxa = z3.BitVecs("malo mahi mxa", 32)
    suite.check_sat_mutation(
        "ushr_without_zero_crossing_split_unsound",
        z3.And(
            malo <= mahi,
            malo <= mxa,
            mxa <= mahi,
            z3.Not(
                z3.And(
                    z3.LShR(malo, 1) <= z3.LShR(mxa, 1),
                    z3.LShR(mxa, 1) <= z3.LShR(mahi, 1),
                )
            ),
        ),
    )

    # 3. evalCmp & refineLeft across 2-interval x, y (QF_LIA)
    kmin, kmax = bv_min(64), bv_max(64)
    xh2, xl0, xu0, xl1, xu1, x_wf, x_min, x_max, x_mem = _interval2_vars("cx", kmin, kmax)
    yh2, yl0, yu0, yl1, yu1, y_wf, y_min, y_max, y_mem = _interval2_vars("cy", kmin, kmax)
    vx, vy = z3.Ints("vx vy")

    pairs_x = [(xl0, xu0, z3.BoolVal(True)), (xl1, xu1, xh2)]
    pairs_y = [(yl0, yu0, z3.BoolVal(True)), (yl1, yu1, yh2)]
    non_disjoint = z3.Or(
        *[
            z3.And(xv, yv, z3.If(xlo >= ylo, xlo, ylo) <= z3.If(xhi <= yhi, xhi, yhi))
            for (xlo, xhi, xv) in pairs_x
            for (ylo, yhi, yv) in pairs_y
        ]
    )
    suite.check_unsat(
        "cmp_eq_false_when_disjoint",
        z3.And(x_wf, y_wf, x_mem(vx), y_mem(vy), z3.Not(non_disjoint), vx == vy),
    )
    suite.check_unsat(
        "cmp_lt_true",
        z3.And(x_wf, y_wf, x_mem(vx), y_mem(vy), x_max < y_min, z3.Not(vx < vy)),
    )
    suite.check_unsat(
        "cmp_lt_false",
        z3.And(x_wf, y_wf, x_mem(vx), y_mem(vy), x_min >= y_max, vx < vy),
    )
    suite.check_unsat(
        "cmp_le_true",
        z3.And(x_wf, y_wf, x_mem(vx), y_mem(vy), x_max <= y_min, z3.Not(vx <= vy)),
    )
    suite.check_unsat(
        "cmp_le_false",
        z3.And(x_wf, y_wf, x_mem(vx), y_mem(vy), x_min > y_max, vx <= vy),
    )

    # refineLeft soundness across all 6 operators & both truth values for INT
    imin, imax = bv_min(32), bv_max(32)
    _, _, _, _, _, rx_wf, _, _, rx_mem = _interval2_vars("rx", imin, imax)
    _, _, _, _, _, ry_wf, rymn, rymx, ry_mem = _interval2_vars("ry", imin, imax)
    rvx, rvy = z3.Ints("rvx rvy")
    common = z3.And(rx_wf, ry_wf, rx_mem(rvx), ry_mem(rvy))
    suite.check_unsat(
        "refine_eq_true",
        z3.And(common, rvx == rvy, z3.Not(z3.And(rx_mem(rvx), ry_mem(rvx)))),
    )
    suite.check_unsat(
        "refine_eq_false_const",
        z3.And(common, rymn == rymx, z3.Not(rvx == rvy), z3.Not(z3.And(rx_mem(rvx), rvx != rymn))),
    )
    suite.check_unsat(
        "refine_neq_const",
        z3.And(common, rymn == rymx, rvx != rvy, z3.Not(z3.And(rx_mem(rvx), rvx != rymn))),
    )
    suite.check_unsat(
        "refine_lt_true",
        z3.And(common, rvx < rvy, z3.Or(rymx <= imin, rvx > rymx - 1)),
    )
    suite.check_unsat(
        "refine_lt_false",
        z3.And(common, z3.Not(rvx < rvy), rvx < rymn),
    )
    suite.check_unsat(
        "refine_le_true",
        z3.And(common, rvx <= rvy, rvx > rymx),
    )
    suite.check_unsat(
        "refine_le_false",
        z3.And(common, z3.Not(rvx <= rvy), z3.Or(rymn >= imax, rvx < rymn + 1)),
    )
    suite.check_unsat(
        "refine_gt_true",
        z3.And(common, rvx > rvy, z3.Or(rymn >= imax, rvx < rymn + 1)),
    )
    suite.check_unsat(
        "refine_gt_false",
        z3.And(common, z3.Not(rvx > rvy), rvx > rymx),
    )
    suite.check_unsat(
        "refine_ge_true",
        z3.And(common, rvx >= rvy, rvx < rymn),
    )
    suite.check_unsat(
        "refine_ge_false",
        z3.And(common, z3.Not(rvx >= rvy), z3.Or(rymx <= imin, rvx > rymx - 1)),
    )


def run() -> SmtSuite:
    t0 = time.monotonic()
    suite = SmtSuite("int_bounds")
    verify_lattice_ops(suite)
    verify_wrap_and_arithmetic(suite)
    verify_mul_bijection_and_div_mod(suite)
    verify_discrete_ranges_and_bitwise_and_cmp(suite)
    suite.summarize(time.monotonic() - t0)
    return suite


if __name__ == "__main__":
    run()
