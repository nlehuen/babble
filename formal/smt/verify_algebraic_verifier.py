"""Z3 (QF_BV / QF_FP) verification of AlgebraicVerifier.java (Sign & 5-flag RelVal).

Verifies:
  1. Wrapping BV32 / BV64 injectivity (neg, +- c, c - x, odd-constant mul) & even-constant mutation.
  2. Monotone & lossless numeric widenings across byte, short, char, int, long, float, double.
  3. RelVal(sign, injective, nanPreserving, zeroPreserving, signAligned) compositional
     soundness invariants on Float32 / Float64 under Float.compare / Double.compare total order
     and IEEE-754 comparisons.
  4. evalIteRel (isFloatSoundMinIte) min/max on integer and IEEE-754 FP types + -0.0 / NaN mutations.
  5. Multi-parameter triangular record constructor injectivity recovery.
"""

from __future__ import annotations

import time
import z3

from smt_common import SmtSuite, bv_max, fp_obs_eq, fp_total_le, fp_total_lt


def verify_bv_injectivity(suite: SmtSuite) -> None:
    # Symbolic multiplier on BV8 (exhaustively proves odd-constant injectivity)
    x8, y8, c8 = z3.BitVecs("x8 y8 c8", 8)
    suite.check_unsat(
        "av_odd_mul_inj_bv8",
        z3.And((c8 & 1) == 1, (x8 * c8) == (y8 * c8), x8 != y8),
    )
    # BV32 / BV64 unary/additive injectivity (symbolic c) + representative odd multipliers
    # (unbounded general c % 2 != 0 proof lives in Lean 4 RewriteRules.lean)
    for bits in (32, 64):
        tag = f"bv{bits}"
        x, y, c = z3.BitVecs("x y c", bits)
        suite.check_unsat(f"av_neg_inj_{tag}", z3.And((-x) == (-y), x != y))
        suite.check_unsat(f"av_add_inj_{tag}", z3.And((x + c) == (y + c), x != y))
        suite.check_unsat(f"av_sub_inj_{tag}", z3.And((x - c) == (y - c), x != y))
        suite.check_unsat(f"av_rsub_inj_{tag}", z3.And((c - x) == (c - y), x != y))
        for cv in (1, -1, 3, -3, 5, 7, 65537, bv_max(bits)):
            cc = z3.BitVecVal(cv, bits)
            suite.check_unsat(
                f"av_odd_mul_inj_{tag}_c{cv}",
                z3.And((x * cc) == (y * cc), x != y),
            )
    # MUTATION: even multiplier x * 2 is NOT injective
    ex, ey = z3.BitVecs("ex ey", 32)
    suite.check_sat_mutation(
        "av_even_mul_not_inj", z3.And((ex * 2) == (ey * 2), ex != ey)
    )


def _widen_expr(x, fk: str, tk: str):
    rm = z3.RNE()
    widths = {"byte": 8, "short": 16, "int": 32, "long": 64}
    if fk == tk:
        return x
    if fk == "char":
        if tk in widths:
            return z3.ZeroExt(widths[tk] - 16, x)
        sort = z3.Float32() if tk == "float" else z3.Float64()
        return z3.fpSignedToFP(rm, z3.ZeroExt(16, x), sort)
    if fk in widths and tk in widths:
        return z3.SignExt(widths[tk] - widths[fk], x)
    if fk in widths and tk in ("float", "double"):
        sort = z3.Float32() if tk == "float" else z3.Float64()
        return z3.fpSignedToFP(rm, x, sort)
    if fk == "float" and tk == "double":
        return z3.fpToFP(rm, x, z3.Float64())
    raise ValueError(f"Unexpected widening {fk} -> {tk}")


def verify_numeric_widenings(suite: SmtSuite) -> None:
    ranks = {"byte": 0, "short": 1, "int": 2, "long": 3, "float": 4, "double": 5}

    def pair_vars(kind: str):
        if kind == "char":
            return z3.BitVec("x", 16), z3.BitVec("y", 16)
        if kind == "byte":
            return z3.BitVec("x", 8), z3.BitVec("y", 8)
        if kind == "short":
            return z3.BitVec("x", 16), z3.BitVec("y", 16)
        if kind == "int":
            return z3.BitVec("x", 32), z3.BitVec("y", 32)
        if kind == "long":
            return z3.BitVec("x", 64), z3.BitVec("y", 64)
        if kind == "float":
            return z3.FP("x", z3.Float32()), z3.FP("y", z3.Float32())
        return z3.FP("x", z3.Float64()), z3.FP("y", z3.Float64())

    def ordered_le(a, b, kind: str) -> z3.BoolRef:
        if kind == "char":
            return z3.ULE(a, b)
        if kind in ("float", "double"):
            return fp_total_le(a, b)
        return a <= b

    # Check isMonotoneNumericWidening
    for fk in ("byte", "short", "char", "int", "long", "float", "double"):
        for tk in ("byte", "short", "int", "long", "float", "double"):
            if fk == "char":
                if ranks[tk] < 2:
                    continue
            elif ranks[fk] > ranks[tk]:
                continue
            x, y = pair_vars(fk)
            wx, wy = _widen_expr(x, fk, tk), _widen_expr(y, fk, tk)
            suite.check_unsat(
                f"widen_mono_{fk}_to_{tk}",
                z3.And(ordered_le(x, y, fk), z3.Not(ordered_le(wx, wy, tk))),
            )

    # Check isLosslessWidening injectivity (eq equivalence modulo NaN for float->double)
    for fk in ("byte", "short", "char", "int", "long", "float"):
        for tk in ("short", "int", "long", "float", "double"):
            if fk == "char":
                lossless = ranks[tk] >= 2
            else:
                sr, dr = ranks[fk], ranks[tk]
                lossless = sr < dr and not (sr == 2 and dr == 4) and not (sr == 3 and dr >= 4)
            if not lossless:
                continue
            x, y = pair_vars(fk)
            wx, wy = _widen_expr(x, fk, tk), _widen_expr(y, fk, tk)
            if fk == "float":
                eq_src = fp_obs_eq(x, y)
                eq_dst = fp_obs_eq(wx, wy)
            elif tk in ("float", "double"):
                eq_src = x == y
                eq_dst = fp_obs_eq(wx, wy)
            else:
                eq_src = x == y
                eq_dst = wx == wy
            suite.check_unsat(f"widen_inj_{fk}_to_{tk}", z3.And(eq_dst, z3.Not(eq_src)))


def verify_fp_relval_rules(suite: SmtSuite) -> None:
    """Verify FP32 / FP64 RelVal transfer rules against Float.compare / Double.compare total order."""
    rm = z3.RNE()

    # Fast exact symbolic componentwise monotonicity and symbolic-k soundness on miniature IEEE-754 FPSort(3, 4)
    # (exhaustively covers normals, subnormals, -0.0, +0.0, -Inf, +Inf, NaN, and RNE rounding)
    mini = z3.FPSort(3, 4)
    mu1, mv1, mu2, mv2 = z3.FPs("mu1 mv1 mu2 mv2", mini)
    no_opp_u = z3.Not(z3.And(z3.fpIsInf(mu1), z3.fpIsInf(mu2), z3.fpIsNegative(mu1) != z3.fpIsNegative(mu2)))
    no_opp_v = z3.Not(z3.And(z3.fpIsInf(mv1), z3.fpIsInf(mv2), z3.fpIsNegative(mv1) != z3.fpIsNegative(mv2)))
    suite.check_unsat(
        "fpmini_add_componentwise_mono_safe",
        z3.And(
            fp_total_le(mu1, mv1),
            fp_total_le(mu2, mv2),
            no_opp_u,
            no_opp_v,
            z3.Not(fp_total_le(z3.fpAdd(rm, mu1, mu2), z3.fpAdd(rm, mv1, mv2))),
        ),
    )
    no_same_u = z3.Not(z3.And(z3.fpIsInf(mu1), z3.fpIsInf(mu2), z3.fpIsNegative(mu1) == z3.fpIsNegative(mu2)))
    no_same_v = z3.Not(z3.And(z3.fpIsInf(mv1), z3.fpIsInf(mv2), z3.fpIsNegative(mv1) == z3.fpIsNegative(mv2)))
    r_anti = z3.And(
        z3.fpIsNaN(mu2) == z3.fpIsNaN(mv2),
        z3.Implies(z3.Not(z3.fpIsNaN(mu2)), fp_total_le(mv2, mu2)),
    )
    suite.check_unsat(
        "fpmini_sub_componentwise_mono_safe",
        z3.And(
            fp_total_le(mu1, mv1),
            r_anti,
            no_same_u,
            no_same_v,
            z3.Not(fp_total_le(z3.fpSub(rm, mu1, mu2), z3.fpSub(rm, mv1, mv2))),
        ),
    )
    mx, my, mk = z3.FPs("mx my mk", mini)
    mk_finite = z3.And(z3.Not(z3.fpIsNaN(mk)), z3.Not(z3.fpIsInf(mk)))
    for nm, expr_x, expr_y in (
        ("add_k", z3.fpAdd(rm, mx, mk), z3.fpAdd(rm, my, mk)),
        ("sub_k", z3.fpSub(rm, mx, mk), z3.fpSub(rm, my, mk)),
        ("rsub_neg_k", -z3.fpSub(rm, mk, mx), -z3.fpSub(rm, mk, my)),
        ("min_c_le_x", z3.If(z3.fpLEQ(mk, mx), mk, mx), z3.If(z3.fpLEQ(mk, my), mk, my)),
        ("min_x_lt_c", z3.If(z3.fpLT(mx, mk), mx, mk), z3.If(z3.fpLT(my, mk), my, mk)),
        ("min_c_gt_x", z3.If(z3.fpGT(mk, mx), mx, mk), z3.If(z3.fpGT(mk, my), my, mk)),
        ("min_x_ge_c", z3.If(z3.fpGEQ(mx, mk), mk, mx), z3.If(z3.fpGEQ(my, mk), mk, my)),
    ):
        suite.check_unsat(
            f"fpmini_{nm}_symbolic",
            z3.And(mk_finite, fp_total_le(mx, my), z3.Not(fp_total_le(expr_x, expr_y))),
        )

    for sname, sort, half_max_val, shift_consts, include_fp64_arith in (
        (
            "fp32",
            z3.Float32(),
            float.fromhex("0x1.fffffep126"),
            (
                -0.0,
                0.0,
                1.0,
                -1.0,
                float.fromhex("0x1.fffffep126"),
                -float.fromhex("0x1.fffffep127"),
            ),
            True,
        ),
        (
            "fp64",
            z3.Float64(),
            float.fromhex("0x1.fffffffffffffp1022"),
            (
                -0.0,
                0.0,
                1.0,
                -1.0,
                float.fromhex("0x1.fffffffffffffp1022"),
                -float.fromhex("0x1.fffffffffffffp1022"),
            ),
            False,
        ),
    ):
        x, y = z3.FPs("x y", sort)
        half_max = z3.FPVal(half_max_val, sort)
        no_nan = z3.And(z3.Not(z3.fpIsNaN(x)), z3.Not(z3.fpIsNaN(y)))

        # 1. Negation is antitone on non-NaN (DEC) and double-negation restores total_le
        suite.check_unsat(
            f"{sname}_neg_nonnan_anti",
            z3.And(no_nan, fp_total_le(x, y), z3.Not(fp_total_le(-y, -x))),
        )
        suite.check_unsat(
            f"{sname}_neg_neg_total",
            z3.And(fp_total_le(x, y), z3.Not(fp_total_le(-(-x), -(-y)))),
        )

        # 2. x + k, x - k, -(k - x), and isFloatSoundMinIte across concrete boundary k constants
        for kv in shift_consts:
            kc = z3.FPVal(kv, sort)
            if include_fp64_arith or kv == 0.0:
                suite.check_unsat(
                    f"{sname}_add_const_total_{kv}",
                    z3.And(
                        fp_total_le(x, y),
                        z3.Not(fp_total_le(z3.fpAdd(rm, x, kc), z3.fpAdd(rm, y, kc))),
                    ),
                )
                suite.check_unsat(
                    f"{sname}_sub_const_total_{kv}",
                    z3.And(
                        fp_total_le(x, y),
                        z3.Not(fp_total_le(z3.fpSub(rm, x, kc), z3.fpSub(rm, y, kc))),
                    ),
                )
            if include_fp64_arith:
                suite.check_unsat(
                    f"{sname}_rsub_const_neg_total_{kv}",
                    z3.And(
                        fp_total_le(x, y),
                        z3.Not(fp_total_le(-(z3.fpSub(rm, kc, x)), -(z3.fpSub(rm, kc, y)))),
                    ),
                )
            suite.check_unsat(
                f"{sname}_sound_min_c_le_x_{kv}",
                z3.And(
                    fp_total_le(x, y),
                    z3.Not(fp_total_le(z3.If(z3.fpLEQ(kc, x), kc, x), z3.If(z3.fpLEQ(kc, y), kc, y))),
                ),
            )
            suite.check_unsat(
                f"{sname}_sound_min_x_lt_c_{kv}",
                z3.And(
                    fp_total_le(x, y),
                    z3.Not(fp_total_le(z3.If(z3.fpLT(x, kc), x, kc), z3.If(z3.fpLT(y, kc), y, kc))),
                ),
            )
            suite.check_unsat(
                f"{sname}_sound_min_c_gt_x_{kv}",
                z3.And(
                    fp_total_le(x, y),
                    z3.Not(fp_total_le(z3.If(z3.fpGT(kc, x), x, kc), z3.If(z3.fpGT(kc, y), y, kc))),
                ),
            )
            suite.check_unsat(
                f"{sname}_sound_min_x_ge_c_{kv}",
                z3.And(
                    fp_total_le(x, y),
                    z3.Not(fp_total_le(z3.If(z3.fpGEQ(x, kc), kc, x), z3.If(z3.fpGEQ(y, kc), kc, y))),
                ),
            )

        # 3. AlgebraicVerifier L702-738 signAligned symbolic invariant on full Float32 / Float64
        ks = z3.FP("ks", sort)
        ks_half = z3.And(z3.Not(z3.fpIsNaN(ks)), z3.fpLEQ(z3.fpAbs(ks), half_max))
        zero_p = z3.fpPlusZero(sort)
        x_non_nan = z3.Not(z3.fpIsNaN(x))
        is_pos_inf = lambda v: z3.And(z3.fpIsInf(v), z3.Not(z3.fpIsNegative(v)))
        is_neg_inf = lambda v: z3.And(z3.fpIsInf(v), z3.fpIsNegative(v))
        xk_add = z3.fpAdd(rm, x, ks)
        xk_sub = z3.fpSub(rm, x, ks)
        suite.check_unsat(
            f"{sname}_sign_aligned_pos_no_neginf",
            z3.And(ks_half, x_non_nan, z3.fpGEQ(x, zero_p), is_neg_inf(xk_add)),
        )
        suite.check_unsat(
            f"{sname}_sign_aligned_neg_no_posinf",
            z3.And(ks_half, x_non_nan, z3.fpLEQ(x, zero_p), is_pos_inf(xk_add)),
        )
        suite.check_unsat(
            f"{sname}_sign_aligned_sub_pos_no_neginf",
            z3.And(ks_half, x_non_nan, z3.fpGEQ(x, zero_p), is_neg_inf(xk_sub)),
        )
        suite.check_unsat(
            f"{sname}_sign_aligned_sub_neg_no_posinf",
            z3.And(ks_half, x_non_nan, z3.fpLEQ(x, zero_p), is_pos_inf(xk_sub)),
        )

        # Zero-shift concrete checks directly on two-varying composition
        for idx, (k1v, k2v) in enumerate(((0.0, 0.0), (-0.0, 0.0))):
            k1c = z3.FPVal(k1v, sort)
            k2c = z3.FPVal(k2v, sort)
            lx, ly = z3.fpAdd(rm, x, k1c), z3.fpAdd(rm, y, k1c)
            rx, ry = z3.fpAdd(rm, x, k2c), z3.fpAdd(rm, y, k2c)
            suite.check_unsat(
                f"{sname}_two_varying_add_zero_{idx}",
                z3.And(
                    fp_total_le(x, y),
                    z3.Not(fp_total_le(z3.fpAdd(rm, lx, rx), z3.fpAdd(rm, ly, ry))),
                ),
            )

        # 4. MUL / DIV by non-zero finite constant k (AlgebraicVerifier L740-779)
        const_vals = (0.5, -0.5, 2.0, -2.0) if include_fp64_arith else (2.0,)
        for kv in const_vals:
            kc = z3.FPVal(kv, sort)
            if kv > 0.0:
                suite.check_unsat(
                    f"{sname}_mul_pos_k{kv}",
                    z3.And(
                        fp_total_le(x, y),
                        z3.Not(fp_total_le(z3.fpMul(rm, x, kc), z3.fpMul(rm, y, kc))),
                    ),
                )
                if include_fp64_arith:
                    suite.check_unsat(
                        f"{sname}_div_pos_k{kv}",
                        z3.And(
                            fp_total_le(x, y),
                            z3.Not(fp_total_le(z3.fpDiv(rm, x, kc), z3.fpDiv(rm, y, kc))),
                        ),
                    )
            else:
                suite.check_unsat(
                    f"{sname}_mul_neg_k{kv}_anti_nonnan",
                    z3.And(
                        no_nan,
                        fp_total_le(x, y),
                        z3.Not(fp_total_le(z3.fpMul(rm, y, kc), z3.fpMul(rm, x, kc))),
                    ),
                )
                suite.check_unsat(
                    f"{sname}_mul_neg_k{kv}_double_neg",
                    z3.And(
                        fp_total_le(x, y),
                        z3.Not(fp_total_le(-(z3.fpMul(rm, x, kc)), -(z3.fpMul(rm, y, kc)))),
                    ),
                )
                suite.check_unsat(
                    f"{sname}_div_neg_k{kv}_double_neg",
                    z3.And(
                        fp_total_le(x, y),
                        z3.Not(fp_total_le(-(z3.fpDiv(rm, x, kc)), -(z3.fpDiv(rm, y, kc)))),
                    ),
                )

    # MUTATION checks on Float32:
    fx, fy = z3.FPs("fx fy", z3.Float32())
    pz32 = z3.fpPlusZero(z3.Float32())
    # 1) x * (-0.0) violates monotonicity (-0.0 at x=+1.0 < +0.0 at x=-1.0!)
    suite.check_sat_mutation(
        "av_mul_minus_zero_not_monotone",
        z3.And(
            fp_total_le(fx, fy),
            z3.Not(
                fp_total_le(
                    z3.fpMul(rm, fx, z3.fpMinusZero(z3.Float32())),
                    z3.fpMul(rm, fy, z3.fpMinusZero(z3.Float32())),
                )
            ),
        ),
    )
    # 2) if x <= -0.0 then x else -0.0 violates Float.compare(-0.0, +0.0) < 0
    nz32 = z3.fpMinusZero(z3.Float32())
    bad_min_x = z3.If(z3.fpLEQ(fx, nz32), fx, nz32)
    bad_min_y = z3.If(z3.fpLEQ(fy, nz32), fy, nz32)
    suite.check_sat_mutation(
        "av_min_le_minus_zero_variation",
        z3.And(fp_total_le(fx, fy), z3.Not(fp_total_le(bad_min_x, bad_min_y))),
    )
    # 3) max(x, 0.0) = if x > 0.0 then x else 0.0 drops NaN down to 0.0 (violating NaN at TOP!)
    bad_max_x = z3.If(z3.fpGT(fx, pz32), fx, pz32)
    bad_max_y = z3.If(z3.fpGT(fy, pz32), fy, pz32)
    suite.check_sat_mutation(
        "av_max_drops_nan_below_finite",
        z3.And(fp_total_le(fx, fy), z3.Not(fp_total_le(bad_max_x, bad_max_y))),
    )
    # 4) MUTATION proving signAligned is REQUIRED when combining two Sign.INC float terms:
    #    ((x + 2e38) + 2e38) + ((x - 2e38) - 2e38) sums two Sign.INC functions that hit
    #    (+Inf) + (-Inf) = NaN at finite x (NaN > +Inf violates Double.compare monotonicity!).
    big = z3.FPVal(2.0e38, z3.Float32())
    nbig = z3.FPVal(-2.0e38, z3.Float32())
    gx = z3.fpAdd(rm, z3.fpAdd(rm, fx, big), big)
    gy = z3.fpAdd(rm, z3.fpAdd(rm, fy, big), big)
    hx = z3.fpAdd(rm, z3.fpAdd(rm, fx, nbig), nbig)
    hy = z3.fpAdd(rm, z3.fpAdd(rm, fy, nbig), nbig)
    suite.check_sat_mutation(
        "av_two_unaligned_inc_violates_mono",
        z3.And(
            fp_total_le(fx, fy),
            z3.Not(fp_total_le(z3.fpAdd(rm, gx, hx), z3.fpAdd(rm, gy, hy))),
        ),
    )


def verify_triangular_ctor_and_mut(suite: SmtSuite) -> None:
    """Verify multi-parameter triangular record constructor injectivity & mut idempotence."""
    # Example triangular system: Record(f0(p0), f1(p0, p1)) where f0 is injective in p0
    # and f1(p0, p1) = (p0 + p1) is injective in p1 for fixed p0 (BV32).
    p0, p1, q0, q1 = z3.BitVecs("p0 p1 q0 q1", 32)
    f0 = z3.Function("f0", z3.BitVecSort(32), z3.BitVecSort(32))
    inj_f0 = z3.ForAll([p0, q0], z3.Implies(f0(p0) == f0(q0), p0 == q0))
    suite.check_unsat(
        "av_triangular_ctor_inj",
        z3.And(
            inj_f0,
            f0(p0) == f0(q0),
            (p0 + p1) == (q0 + q1),
            z3.Or(p0 != q0, p1 != q1),
        ),
    )
    # FieldTransition idempotence / commutativity (checked modulo constant param & wrapping BV32):
    s0, x, y = z3.BitVecs("s0 x y", 32)
    step_bit_or = lambda s, v: s | v
    suite.check_unsat(
        "av_mut_field_idemp_bitor", step_bit_or(step_bit_or(s0, x), x) != step_bit_or(s0, x)
    )
    suite.check_unsat(
        "av_mut_field_comm_add", (s0 + x + y) != (s0 + y + x)
    )


def run() -> SmtSuite:
    t0 = time.monotonic()
    suite = SmtSuite("algebraic_verifier")
    verify_bv_injectivity(suite)
    verify_numeric_widenings(suite)
    verify_fp_relval_rules(suite)
    verify_triangular_ctor_and_mut(suite)
    suite.summarize(time.monotonic() - t0)
    return suite


if __name__ == "__main__":
    run()
