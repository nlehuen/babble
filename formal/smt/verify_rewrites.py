"""Z3 (QF_BV / QF_FP) verification of Babble E-graph & ProvenConvert rewrite rules.

Covers:
  - AlgebraicRules.java (integral +, -, *, //, %, bool, unary monotone/injective)
  - BitwiseRules.java (~, &, |, ^, <<, >>, >>>, boolean bitwise)
  - ConversionRules.java + HirSccpBounds/HirConstFolder BIP064-I2 ProvenConvert rules
  - VerifierRules.java (div identity, distributivity, FP commutativity/neg, ITE min/max/abs)
"""

from __future__ import annotations

import time
import z3

from smt_common import (
    SmtSuite,
    bv_max,
    bv_min,
    fp_obs_eq,
    java_floor_div,
    java_floor_mod,
    java_shl,
    java_shr,
    java_ushr,
    mul_cannot_overflow,
)


def verify_algebraic_rules(suite: SmtSuite) -> None:
    for bits in (32, 64):
        tag = f"bv{bits}"
        x, y, z, c1, c2 = z3.BitVecs("x y z c1 c2", bits)
        zero = z3.BitVecVal(0, bits)
        one = z3.BitVecVal(1, bits)
        m1 = z3.BitVecVal(-1, bits)

        # integralAddRules
        suite.check_unsat(f"add_zero_r_{tag}", (x + zero) != x)
        suite.check_unsat(f"add_zero_l_{tag}", (zero + x) != x)
        suite.check_unsat(f"cancel_sub_add_{tag}", ((x - y) + y) != x)
        suite.check_unsat(f"add_neg_r_{tag}", (x + (-y)) != (x - y))
        suite.check_unsat(f"add_neg_l_{tag}", ((-y) + x) != (x - y))
        suite.check_unsat(f"const_add_add_{tag}", ((x + c1) + c2) != (x + (c1 + c2)))
        suite.check_unsat(f"const_sub_add_{tag}", ((x - c1) + c2) != (x + (c2 - c1)))
        suite.check_unsat(f"const_rsub_add_{tag}", ((c1 - y) + c2) != ((c1 + c2) - y))
        suite.check_unsat(
            f"two_sided_add_{tag}", ((x + c1) + (y + c2)) != ((x + y) + (c1 + c2))
        )
        suite.check_unsat(f"add_comm_{tag}", (x + y) != (y + x))
        suite.check_unsat(f"add_assoc_{tag}", ((x + y) + z) != (x + (y + z)))

        # integralSubRules
        suite.check_unsat(f"neg_neg_{tag}", (-(-x)) != x)
        suite.check_unsat(f"sub_zero_r_{tag}", (x - zero) != x)
        suite.check_unsat(f"sub_zero_l_{tag}", (zero - y) != (-y))
        suite.check_unsat(f"sub_self_{tag}", (x - x) != zero)
        suite.check_unsat(f"cancel_add_sub_r_{tag}", ((x + y) - y) != x)
        suite.check_unsat(f"cancel_add_sub_l_{tag}", ((x + y) - x) != y)
        suite.check_unsat(f"cancel_sub_sub_l_{tag}", ((x - y) - x) != (-y))
        suite.check_unsat(f"sub_neg_{tag}", (x - (-y)) != (x + y))
        suite.check_unsat(f"const_add_sub_{tag}", ((x + c1) - c2) != (x + (c1 - c2)))
        suite.check_unsat(f"const_sub_sub_{tag}", ((x - c1) - c2) != (x - (c1 + c2)))
        suite.check_unsat(f"const_lsub_sub_{tag}", ((c1 - y) - c2) != ((c1 - c2) - y))
        suite.check_unsat(
            f"two_sided_sub_{tag}", ((x + c1) - (y + c2)) != ((x - y) + (c1 - c2))
        )

        # integralMulRules
        suite.check_unsat(f"mul_one_r_{tag}", (x * one) != x)
        suite.check_unsat(f"mul_one_l_{tag}", (one * x) != x)
        suite.check_unsat(f"mul_zero_r_{tag}", (x * zero) != zero)
        suite.check_unsat(f"mul_zero_l_{tag}", (zero * x) != zero)
        suite.check_unsat(f"const_mul_mul_{tag}", ((x * c1) * c2) != (x * (c1 * c2)))
        suite.check_unsat(
            f"two_sided_mul_{tag}", ((x * c1) * (y * c2)) != ((x * y) * (c1 * c2))
        )
        suite.check_unsat(f"mul_comm_{tag}", (x * y) != (y * x))
        suite.check_unsat(f"mul_assoc_{tag}", ((x * y) * z) != (x * (y * z)))

        # integralModRules (floored // and %)
        suite.check_unsat(f"mod_one_{tag}", java_floor_mod(x, one) != zero)
        suite.check_unsat(f"mod_minus_one_{tag}", java_floor_mod(x, m1) != zero)
        suite.check_unsat(f"mod_zero_l_{tag}", z3.And(y != zero, java_floor_mod(zero, y) != zero))
        suite.check_unsat(f"mod_self_{tag}", z3.And(y != zero, java_floor_mod(y, y) != zero))
        suite.check_unsat(f"fdiv_one_{tag}", java_floor_div(x, one) != x)
        suite.check_unsat(f"fdiv_minus_one_{tag}", java_floor_div(x, m1) != (-x))
        suite.check_unsat(
            f"fdiv_zero_l_{tag}", z3.And(y != zero, java_floor_div(zero, y) != zero)
        )
        suite.check_unsat(f"fdiv_self_{tag}", z3.And(y != zero, java_floor_div(y, y) != one))

    # Symbolic bit-exact BV8 (captures two's-complement wraparound & MIN_VALUE // -1) +
    # BV32/BV64 representative divisors + Z3 Int fdiv_mul_cancel; full symbolic BV32/BV64
    # division reconstruction/idempotence/cancellation are proven in Lean 4 RewriteRules.lean.
    x8, y8 = z3.BitVecs("x8 y8", 8)
    xlo8, xhi8, blo8, bhi8 = z3.BitVecs("xlo8 xhi8 blo8 bhi8", 8)
    suite.check_unsat(
        "mod_idemp_bv8",
        z3.And(y8 != 0, java_floor_mod(java_floor_mod(x8, y8), y8) != java_floor_mod(x8, y8)),
    )
    suite.check_unsat(
        "fdiv_mul_cancel_bv8",
        z3.And(
            z3.Or(bhi8 < 0, blo8 > 0),
            xlo8 <= x8,
            x8 <= xhi8,
            blo8 <= y8,
            y8 <= bhi8,
            mul_cannot_overflow(xlo8, xhi8, blo8, bhi8, 8),
            java_floor_div(x8 * y8, y8) != x8,
        ),
    )
    # Arbitrary-width exact mathematical proof that 4-corner mulCannotOverflow bounds x * y:
    ix_m, iy_m, ixlo, ixhi, iblo, ibhi, ikmin, ikmax = z3.Ints(
        "ix_m iy_m ixlo ixhi iblo ibhi ikmin ikmax"
    )
    corners_int = [ixlo * iblo, ixlo * ibhi, ixhi * iblo, ixhi * ibhi]
    suite.check_unsat(
        "int_mul_cannot_overflow",
        z3.And(
            ixlo <= ix_m,
            ix_m <= ixhi,
            iblo <= iy_m,
            iy_m <= ibhi,
            *[z3.And(c >= ikmin, c <= ikmax) for c in corners_int],
            z3.Or(ix_m * iy_m < ikmin, ix_m * iy_m > ikmax),
        ),
    )
    for bits in (32, 64):
        tag = f"bv{bits}"
        x = z3.BitVec("x", bits)
        divs = (
            (2, -2, 3, -3, 7, -10, 64, bv_min(bits) + 1, bv_max(bits))
            if bits == 32
            else (2, -2, 3, -3, 64, bv_min(bits) + 1, bv_max(bits))
        )
        w2 = bits * 2 + 2
        for dv in divs:
            d = z3.BitVecVal(dv, bits)
            suite.check_unsat(
                f"mod_idemp_{tag}_d{dv}",
                java_floor_mod(java_floor_mod(x, d), d) != java_floor_mod(x, d),
            )
            # Check (x * d) // d == x when product does not overflow
            extra_bits = max(2, abs(dv).bit_length() + 2)
            p_w = bits + extra_bits
            p_ext = z3.SignExt(extra_bits, x) * z3.BitVecVal(dv, p_w)
            suite.check_unsat(
                f"fdiv_mul_cancel_{tag}_d{dv}",
                z3.And(
                    p_ext >= bv_min(bits),
                    p_ext <= bv_max(bits),
                    java_floor_div(x * d, d) != x,
                ),
                timeout_ms=60000 if bits == 64 else None,
            )

        # Positive narrowerKindBounds -> INT -> LONG non-overflow bound check (65-bit > 2^62 max |xi*yi|)
        if bits == 64:
            xi, yi = z3.BitVecs("xi yi", 32)
            pi = z3.SignExt(33, xi) * z3.SignExt(33, yi)
            suite.check_unsat(
                "narrower_int_in_long_no_overflow",
                z3.Or(pi < bv_min(64), pi > bv_max(64)),
                timeout_ms=30000,
            )
            xb, yb = z3.BitVecs("xb yb", 16)
            pb = z3.SignExt(17, xb) * z3.SignExt(17, yb)
            suite.check_unsat(
                "narrower_short_in_int_no_overflow",
                z3.Or(pb < bv_min(32), pb > bv_max(32)),
            )

    # Full-width Z3 Int cancellation for exact non-overflow products
    ix, iy = z3.Ints("ix iy")
    int_fdiv = lambda a_i, b_i: z3.If(b_i > 0, a_i / b_i, (-a_i) / (-b_i))
    suite.check_unsat("int_fdiv_mul_cancel", z3.And(iy != 0, int_fdiv(ix * iy, iy) != ix))

    # MUTATION: dropping mulCannotOverflow on (x * b) // b must fail (sat)
    mx, my = z3.BitVecs("mx my", 32)
    suite.check_sat_mutation(
        "fdiv_mul_without_overflow_guard",
        z3.And(my != 0, java_floor_div(mx * my, my) != mx),
    )

    # booleanRules
    p = z3.Bool("p")
    suite.check_unsat("not_not", z3.Not(z3.Not(p)) != p)
    suite.check_unsat("bool_eq_true", (p == z3.BoolVal(True)) != p)
    suite.check_unsat("bool_eq_false", (p == z3.BoolVal(False)) != z3.Not(p))
    suite.check_unsat("bool_neq_true", (p != z3.BoolVal(True)) != z3.Not(p))
    suite.check_unsat("bool_neq_false", (p != z3.BoolVal(False)) != p)

    # Exact ordered negation on integers + ==/!= negation on FP32/FP64
    ai, bi = z3.BitVecs("ai bi", 32)
    suite.check_unsat("bv_not_lt", z3.Not(ai < bi) != (ai >= bi))
    suite.check_unsat("bv_not_le", z3.Not(ai <= bi) != (ai > bi))
    suite.check_unsat("bv_not_gt", z3.Not(ai > bi) != (ai <= bi))
    suite.check_unsat("bv_not_ge", z3.Not(ai >= bi) != (ai < bi))
    suite.check_unsat("bv_not_eq", z3.Not(ai == bi) != (ai != bi))
    suite.check_unsat("bv_not_neq", z3.Not(ai != bi) != (ai == bi))
    suite.check_unsat("bv_refl_eq", (ai == ai) != z3.BoolVal(True))
    suite.check_unsat("bv_refl_neq", (ai != ai) != z3.BoolVal(False))

    for sort_name, sort in (("fp32", z3.Float32()), ("fp64", z3.Float64())):
        fa, fb = z3.FPs("fa fb", sort)
        # Runtime BIP061-I5: != is !(fa == fb), so !(fa == fb) <-> fa != fb and !(fa != fb) <-> fa == fb
        feq = z3.fpEQ(fa, fb)
        fneq = z3.Not(feq)
        suite.check_unsat(f"{sort_name}_not_eq", z3.Not(feq) != fneq)
        suite.check_unsat(f"{sort_name}_not_neq", z3.Not(fneq) != feq)

    # MUTATION: !(a < b) -> a >= b on Float32 MUST be rejected (NaN violates it!)
    fa32, fb32 = z3.FPs("fa32 fb32", z3.Float32())
    suite.check_sat_mutation(
        "fp32_not_lt_to_ge", z3.Not(z3.fpLT(fa32, fb32)) != z3.fpGEQ(fa32, fb32)
    )
    # MUTATION: a == a -> true on Float32 MUST be rejected (NaN == NaN is false under BIP061-I5!)
    suite.check_sat_mutation("fp32_refl_eq", z3.fpEQ(fa32, fa32) != z3.BoolVal(True))
    # MUTATION: x + 0.0 -> x on Float32 MUST be rejected (-0.0 + 0.0 == +0.0)
    suite.check_sat_mutation(
        "fp32_add_zero",
        z3.Not(fp_obs_eq(z3.fpAdd(z3.RNE(), fa32, z3.fpPlusZero(z3.Float32())), fa32)),
    )

    # injectiveAndMonotoneRules: f(a) == f(b) <-> a == b and f(a) < f(b) <-> a < b
    f = z3.Function("f_inj", z3.BitVecSort(32), z3.BitVecSort(32))
    a1, a2, b1, b2 = z3.BitVecs("a1 a2 b1 b2", 32)
    inj_ax = z3.ForAll([a1, a2], z3.Implies(f(a1) == f(a2), a1 == a2))
    suite.check_unsat(
        "inj_eq_cancel",
        z3.And(inj_ax, (f(b1) == f(b2)) != (b1 == b2)),
    )
    fi = z3.Function("f_mono_inj", z3.IntSort(), z3.IntSort())
    ia1, ia2, ib1, ib2 = z3.Ints("ia1 ia2 ib1 ib2")
    inj_int = z3.ForAll([ia1, ia2], z3.Implies(fi(ia1) == fi(ia2), ia1 == ia2))
    mono_int = z3.ForAll([ia1, ia2], z3.Implies(ia1 <= ia2, fi(ia1) <= fi(ia2)))
    suite.check_unsat(
        "mono_inj_lt_cancel",
        z3.And(inj_int, mono_int, (fi(ib1) < fi(ib2)) != (ib1 < ib2)),
    )
    suite.check_unsat(
        "mono_inj_le_cancel",
        z3.And(inj_int, mono_int, (fi(ib1) <= fi(ib2)) != (ib1 <= ib2)),
    )


def verify_bitwise_rules(suite: SmtSuite) -> None:
    for bits in (32, 64):
        tag = f"bv{bits}"
        x, y, z, c1, c2 = z3.BitVecs("x y z c1 c2", bits)
        zero = z3.BitVecVal(0, bits)
        all1 = z3.BitVecVal(-1, bits)
        mask = z3.BitVecVal(bits - 1, bits)

        # bitNotRules
        suite.check_unsat(f"bitnot_invol_{tag}", (~(~x)) != x)

        # bitAndRules
        suite.check_unsat(f"and_all1_{tag}", (x & all1) != x)
        suite.check_unsat(f"and_zero_{tag}", (x & zero) != zero)
        suite.check_unsat(f"and_self_{tag}", (x & x) != x)
        suite.check_unsat(f"and_not_{tag}", (x & (~x)) != zero)
        suite.check_unsat(f"and_const_chain_{tag}", ((x & c1) & c2) != (x & (c1 & c2)))
        suite.check_unsat(
            f"and_two_const_{tag}", ((x & c1) & (y & c2)) != ((x & y) & (c1 & c2))
        )

        # bitOrRules
        suite.check_unsat(f"or_zero_{tag}", (x | zero) != x)
        suite.check_unsat(f"or_all1_{tag}", (x | all1) != all1)
        suite.check_unsat(f"or_self_{tag}", (x | x) != x)
        suite.check_unsat(f"or_not_{tag}", (x | (~x)) != all1)
        suite.check_unsat(f"or_const_chain_{tag}", ((x | c1) | c2) != (x | (c1 | c2)))
        suite.check_unsat(
            f"or_two_const_{tag}", ((x | c1) | (y | c2)) != ((x | y) | (c1 | c2))
        )

        # bitXorRules
        suite.check_unsat(f"xor_zero_{tag}", (x ^ zero) != x)
        suite.check_unsat(f"xor_all1_{tag}", (x ^ all1) != (~x))
        suite.check_unsat(f"xor_self_{tag}", (x ^ x) != zero)
        suite.check_unsat(f"xor_not_{tag}", (x ^ (~x)) != all1)
        suite.check_unsat(f"xor_cancel_r_{tag}", ((x ^ y) ^ y) != x)
        suite.check_unsat(f"xor_cancel_l_{tag}", ((x ^ y) ^ x) != y)
        suite.check_unsat(f"xor_const_chain_{tag}", ((x ^ c1) ^ c2) != (x ^ (c1 ^ c2)))
        suite.check_unsat(
            f"xor_two_const_{tag}", ((x ^ c1) ^ (y ^ c2)) != ((x ^ y) ^ (c1 ^ c2))
        )

        # shiftRules
        suite.check_unsat(
            f"shl_zero_shift_{tag}", z3.And((y & mask) == 0, java_shl(x, y) != x)
        )
        suite.check_unsat(
            f"shr_zero_shift_{tag}", z3.And((y & mask) == 0, java_shr(x, y) != x)
        )
        suite.check_unsat(
            f"ushr_zero_shift_{tag}", z3.And((y & mask) == 0, java_ushr(x, y) != x)
        )
        suite.check_unsat(f"shl_zero_lhs_{tag}", java_shl(zero, y) != zero)
        suite.check_unsat(f"shr_zero_lhs_{tag}", java_shr(zero, y) != zero)
        suite.check_unsat(f"ushr_zero_lhs_{tag}", java_ushr(zero, y) != zero)
        suite.check_unsat(f"shr_all1_lhs_{tag}", java_shr(all1, y) != all1)

    # Boolean &, |, ^
    a, b, c = z3.Bools("a b c")
    suite.check_unsat("bool_xor_cancel", ((a != b) != b) != a)
    suite.check_unsat("bool_xor_true", (a != z3.BoolVal(True)) != z3.Not(a))
    suite.check_unsat("bool_xor_false", (a != z3.BoolVal(False)) != a)


def _cast_bv_or_fp(expr, from_kind: str, to_kind: str):
    """Exact Java primitive conversion semantics between Babble primitive kinds."""
    rm = z3.RNE()
    int_widths = {"byte": 8, "short": 16, "int": 32, "long": 64}
    if from_kind == to_kind:
        return expr

    # Convert source to 64-bit signed (or 16->64 zero-extended for char) first if integral/char
    def to_i64(e, fk: str):
        if fk == "char":
            return z3.ZeroExt(48, e)
        w = int_widths[fk]
        return e if w == 64 else z3.SignExt(64 - w, e)

    if from_kind in ("byte", "short", "char", "int", "long"):
        if to_kind == "char":
            w_src = 16 if from_kind == "char" else int_widths[from_kind]
            if w_src >= 16:
                return z3.Extract(15, 0, expr)
            return z3.Extract(15, 0, z3.SignExt(8, expr))
        if to_kind in int_widths:
            tw = int_widths[to_kind]
            s64 = to_i64(expr, from_kind)
            return s64 if tw == 64 else z3.Extract(tw - 1, 0, s64)
        # To float or double (exact IEEE-754 signed integer conversion)
        target_sort = z3.Float32() if to_kind == "float" else z3.Float64()
        if from_kind == "char":
            return z3.fpSignedToFP(rm, z3.ZeroExt(16, expr), target_sort)
        return z3.fpSignedToFP(rm, expr, target_sort)

    # Float <-> Double
    if from_kind == "float" and to_kind == "double":
        return z3.fpToFP(rm, expr, z3.Float64())
    if from_kind == "double" and to_kind == "float":
        return z3.fpToFP(rm, expr, z3.Float32())
    raise ValueError(f"Unexpected cast {from_kind} -> {to_kind}")


def verify_conversion_and_proven_convert(suite: SmtSuite) -> None:
    ranks = {"byte": 0, "short": 1, "int": 2, "long": 3, "float": 4, "double": 5}

    def fresh_var(kind: str):
        if kind == "char":
            return z3.BitVec("x_char", 16)
        if kind == "byte":
            return z3.BitVec("x_byte", 8)
        if kind == "short":
            return z3.BitVec("x_short", 16)
        if kind == "int":
            return z3.BitVec("x_int", 32)
        if kind == "long":
            return z3.BitVec("x_long", 64)
        if kind == "float":
            return z3.FP("x_float", z3.Float32())
        return z3.FP("x_double", z3.Float64())

    # 1. ConversionRules.convertRules: (r1 <= 3 && r2 <= 3) || (r1 <= 2 && r2 == 5)
    for k0, r0 in ranks.items():
        for k1, r1 in ranks.items():
            if r1 < r0:
                continue
            for k2, r2 in ranks.items():
                if r2 < r1:
                    continue
                if (r1 <= 3 and r2 <= 3) or (r1 <= 2 and r2 == 5):
                    x = fresh_var(k0)
                    c_chain = _cast_bv_or_fp(_cast_bv_or_fp(x, k0, k1), k1, k2)
                    c_direct = _cast_bv_or_fp(x, k0, k2)
                    neq = (
                        z3.Not(fp_obs_eq(c_chain, c_direct))
                        if k2 in ("float", "double")
                        else (c_chain != c_direct)
                    )
                    suite.check_unsat(f"lossless_widen_{k0}_{k1}_{k2}", neq)

    # MUTATION: collapsing int -> float -> double MUST fail (float rounds 25-bit ints!)
    xi = z3.BitVec("xi", 32)
    via_f32 = z3.fpToFP(z3.RNE(), z3.fpSignedToFP(z3.RNE(), xi, z3.Float32()), z3.Float64())
    direct_f64 = z3.fpSignedToFP(z3.RNE(), xi, z3.Float64())
    suite.check_sat_mutation("int_float_double_is_lossy", z3.Not(fp_obs_eq(via_f32, direct_f64)))

    # 2. HirConstFolder.tryFoldProvenConvert losslessIntegral chains (incl. char -> int/long -> to)
    lossless_pairs = [
        ("byte", "short"),
        ("byte", "int"),
        ("byte", "long"),
        ("short", "int"),
        ("short", "long"),
        ("char", "int"),
        ("char", "long"),
        ("int", "long"),
    ]
    all_targets = ("byte", "short", "char", "int", "long", "float", "double")
    for k0, k1 in lossless_pairs:
        for to in all_targets:
            x = fresh_var(k0)
            lhs = _cast_bv_or_fp(_cast_bv_or_fp(x, k0, k1), k1, to)
            rhs = _cast_bv_or_fp(x, k0, to)
            neq = z3.Not(fp_obs_eq(lhs, rhs)) if to in ("float", "double") else (lhs != rhs)
            suite.check_unsat(f"proven_conv_chain_{k0}_{k1}_{to}", neq)

    # 3. Sign-extension shift-pair elision (BIP064-I2):
    #    ProvenConvert[to]((x << needed) >> needed) == ProvenConvert[to](x)
    for src_bits in (32, 64):
        for to_kind, dst_bits in (("byte", 8), ("short", 16), ("int", 32)):
            if dst_bits >= src_bits:
                continue
            needed = src_bits - dst_bits
            x = z3.BitVec("sx", src_bits)
            sh = z3.BitVecVal(needed, src_bits)
            signext = java_shr(java_shl(x, sh), sh)
            lhs = z3.Extract(dst_bits - 1, 0, signext)
            rhs = z3.Extract(dst_bits - 1, 0, x)
            suite.check_unsat(f"signext_shift_pair_{src_bits}_to_{to_kind}", lhs != rhs)

    # MUTATION: using logical shift >>> instead of arithmetic >> breaks sign extension!
    xu = z3.BitVec("ux", 32)
    sh24 = z3.BitVecVal(24, 32)
    suite.check_sat_mutation(
        "ushr_not_signext",
        java_ushr(java_shl(xu, sh24), sh24) != java_shr(java_shl(xu, sh24), sh24),
    )

    # 3b. tryEvalCheckedConstConvert (HirConstFolder.java L919-945):
    # Double (and Float widened to Double) -> discrete integral truncation bounds under RTZ.
    d64 = z3.FP("d64", z3.Float64())
    for dst_k in ("byte", "short", "int"):
        d_min = bv_min({"byte": 8, "short": 16, "int": 32}[dst_k])
        d_max = bv_max({"byte": 8, "short": 16, "int": 32}[dst_k])
        min_excl = z3.FPVal(float(d_min - 1), z3.Float64())
        max_excl = z3.FPVal(float(d_max + 1), z3.Float64())
        cond = z3.And(
            z3.Not(z3.fpIsNaN(d64)),
            z3.fpGT(d64, min_excl),
            z3.fpLT(d64, max_excl),
        )
        # Java (long) d64 uses RTZ and exact result fits in BV64 without saturating
        trunc64 = z3.fpToSBV(z3.RTZ(), d64, z3.BitVecSort(64))
        suite.check_unsat(
            f"checked_fp_to_{dst_k}",
            z3.And(
                cond,
                z3.Or(
                    z3.fpIsInf(d64),
                    trunc64 < d_min,
                    trunc64 > d_max,
                ),
            ),
        )

    neg_2p63 = z3.FPVal(-float(1 << 63), z3.Float64())
    pos_2p63 = z3.FPVal(float(1 << 63), z3.Float64())
    cond_long = z3.And(
        z3.Not(z3.fpIsNaN(d64)),
        z3.Not(z3.fpIsInf(d64)),
        z3.fpGEQ(d64, neg_2p63),
        z3.fpLT(d64, pos_2p63),
    )
    # Check exact round-toward-zero representability inside [-2^63, 2^63 - 1]
    # by testing in BV65 (strictly within BV64 signed limits).
    trunc65 = z3.fpToSBV(z3.RTZ(), d64, z3.BitVecSort(65))
    suite.check_unsat(
        "checked_fp_to_long",
        z3.And(
            cond_long,
            z3.Or(trunc65 < bv_min(64), trunc65 > bv_max(64)),
        ),
    )
    # MUTATION: allowing d <= 0x1p63 on LONG overflows signed 64-bit MAX_VALUE!
    suite.check_sat_mutation(
        "checked_fp_to_long_incl_upper",
        z3.And(
            z3.Not(z3.fpIsNaN(d64)),
            z3.Not(z3.fpIsInf(d64)),
            z3.fpGEQ(d64, neg_2p63),
            z3.fpLEQ(d64, pos_2p63),
            z3.Or(trunc65 < bv_min(64), trunc65 > bv_max(64)),
        ),
    )

    # 4. HirSccpBounds Checked Convert -> ProvenConvert exact range invariant
    # For discrete src -> dst: if ob in [minValue(dst), maxValue(dst)], checked cast
    # never overflows and equals wrapping/truncating ProvenConvert[dst](x).
    bounds_ranges = {
        "byte": (-128, 127),
        "short": (-32768, 32767),
        "char": (0, 65535),
        "int": (bv_min(32), bv_max(32)),
        "long": (bv_min(64), bv_max(64)),
    }
    for src_k, (s_min, s_max) in bounds_ranges.items():
        for dst_k, (d_min, d_max) in bounds_ranges.items():
            # Compare in 65-bit signed mathematical integer space
            x = fresh_var(src_k)
            x65 = (
                z3.ZeroExt(65 - 16, x)
                if src_k == "char"
                else z3.SignExt(65 - x.size(), x)
            )
            dst_val = _cast_bv_or_fp(x, src_k, dst_k)
            dst65 = (
                z3.ZeroExt(65 - 16, dst_val)
                if dst_k == "char"
                else z3.SignExt(65 - dst_val.size(), dst_val)
            )
            in_dst = z3.And(x65 >= d_min, x65 <= d_max)
            suite.check_unsat(
                f"checked_to_proven_{src_k}_{dst_k}",
                z3.And(in_dst, dst65 != x65),
            )


def verify_verifier_rules(suite: SmtSuite) -> None:
    a8, b8 = z3.BitVecs("a8 b8", 8)
    suite.check_unsat(
        "div_identity_bv8",
        z3.And(b8 != 0, (b8 * java_floor_div(a8, b8) + java_floor_mod(a8, b8)) != a8),
    )
    for bits in (32, 64):
        tag = f"bv{bits}"
        a, b = z3.BitVecs("a b", bits)
        # integralDivisionIdentityRule: b * (a // b) + (a % b) == a across boundary divisors
        # (general symbolic BV32/BV64 theorem proved in Lean 4 RewriteRules.lean).
        divs = (
            (1, -1, 2, -2, 3, -3, 7, -10, 64, bv_min(bits) + 1, bv_max(bits))
            if bits == 32
            else (1, -1, 2, -2, 3, -3, 64, bv_min(bits) + 1, bv_max(bits))
        )
        for dv in divs:
            d = z3.BitVecVal(dv, bits)
            suite.check_unsat(
                f"div_identity_{tag}_d{dv}",
                (d * java_floor_div(a, d) + java_floor_mod(a, d)) != a,
                timeout_ms=60000 if bits == 64 else None,
            )
        # integralDistributivityAndNegRules
        suite.check_unsat(f"sub_to_add_neg_{tag}", (a - b) != (a + (-b)))
        suite.check_unsat(f"sub_flip_neg_{tag}", (a - b) != (-(b - a)))
        suite.check_unsat(f"neg_add_{tag}", (-(a + b)) != ((-a) + (-b)))
        suite.check_unsat(f"neg_mul_{tag}", (-(a * b)) != ((-a) * b))
        suite.check_unsat(f"mul_distrib_{tag}", (a * (b + z3.BitVec("c", bits))) != (a * b + a * z3.BitVec("c", bits)))
        suite.check_unsat(f"neg_mul_neg_{tag}", ((-a) * (-b)) != (a * b))

        # iteAndOrderRules: $min, $max, $abs on exact signed BitVec (incl. MIN_VALUE!)
        bv_abs = lambda v: z3.If(v < 0, -v, v)
        bv_min_op = lambda u, v: z3.If(u <= v, u, v)
        bv_max_op = lambda u, v: z3.If(u >= v, u, v)
        zero = z3.BitVecVal(0, bits)
        c = z3.BitVec("c", bits)
        # All 4 ITE comparison forms recognized in VerifierRules.java L268-290
        suite.check_unsat(f"ite_min_lt_{tag}", z3.If(a < b, a, b) != bv_min_op(a, b))
        suite.check_unsat(f"ite_min_le_{tag}", z3.If(a <= b, a, b) != bv_min_op(a, b))
        suite.check_unsat(f"ite_min_gt_{tag}", z3.If(a > b, b, a) != bv_min_op(a, b))
        suite.check_unsat(f"ite_min_ge_{tag}", z3.If(a >= b, b, a) != bv_min_op(a, b))
        suite.check_unsat(f"ite_max_lt_{tag}", z3.If(a < b, b, a) != bv_max_op(a, b))
        suite.check_unsat(f"ite_max_le_{tag}", z3.If(a <= b, b, a) != bv_max_op(a, b))
        suite.check_unsat(f"ite_max_gt_{tag}", z3.If(a > b, a, b) != bv_max_op(a, b))
        suite.check_unsat(f"ite_max_ge_{tag}", z3.If(a >= b, a, b) != bv_max_op(a, b))
        suite.check_unsat(f"ite_abs_lt_{tag}", z3.If(a < zero, -a, a) != bv_abs(a))
        suite.check_unsat(f"ite_abs_le_{tag}", z3.If(a <= zero, -a, a) != bv_abs(a))
        suite.check_unsat(f"ite_abs_gt_{tag}", z3.If(a > zero, a, -a) != bv_abs(a))
        suite.check_unsat(f"ite_abs_ge_{tag}", z3.If(a >= zero, a, -a) != bv_abs(a))
        # min/max/abs algebraic laws + constant distributivity
        suite.check_unsat(f"abs_idemp_{tag}", bv_abs(bv_abs(a)) != bv_abs(a))
        suite.check_unsat(f"abs_neg_{tag}", bv_abs(-a) != bv_abs(a))
        suite.check_unsat(
            f"min_max_distrib_{tag}",
            bv_min_op(bv_max_op(a, b), c)
            != bv_max_op(bv_min_op(a, c), bv_min_op(b, c)),
        )
        suite.check_unsat(
            f"max_min_distrib_{tag}",
            bv_max_op(bv_min_op(a, b), c)
            != bv_min_op(bv_max_op(a, c), bv_max_op(b, c)),
        )

    # Boolean De Morgan & order flips (including FP!)
    p, q = z3.Bools("p q")
    suite.check_unsat("demorgan_and", z3.Not(z3.And(p, q)) != z3.Or(z3.Not(p), z3.Not(q)))
    suite.check_unsat("demorgan_or", z3.Not(z3.Or(p, q)) != z3.And(z3.Not(p), z3.Not(q)))

    # Universal IEEE-754 add/mul commutativity over miniature (FPSort(3,4)) and FP16 (FPSort(5,11))
    # avoids 53-bit SAT multiplier timeouts on Z3 4.8 while checking all special values/rounding.
    for sort_name, sort in (("fp_mini", z3.FPSort(3, 4)), ("fp16", z3.FPSort(5, 11))):
        fa, fb = z3.FPs("fa fb", sort)
        suite.check_unsat(
            f"{sort_name}_add_comm",
            z3.Not(fp_obs_eq(z3.fpAdd(z3.RNE(), fa, fb), z3.fpAdd(z3.RNE(), fb, fa))),
            timeout_ms=30000,
        )
        suite.check_unsat(
            f"{sort_name}_mul_comm",
            z3.Not(fp_obs_eq(z3.fpMul(z3.RNE(), fa, fb), z3.fpMul(z3.RNE(), fb, fa))),
            timeout_ms=30000,
        )

    for sort_name, sort in (("fp32", z3.Float32()), ("fp64", z3.Float64())):
        fa, fb = z3.FPs("fa fb", sort)
        # Flipped order comparisons must agree bit-for-bit on ALL floats (including NaN and +-0.0)
        suite.check_unsat(f"{sort_name}_flip_lt_gt", z3.fpLT(fa, fb) != z3.fpGT(fb, fa))
        suite.check_unsat(f"{sort_name}_flip_le_ge", z3.fpLEQ(fa, fb) != z3.fpGEQ(fb, fa))
        suite.check_unsat(
            f"{sort_name}_neg_neg",
            z3.Not(fp_obs_eq(-(-fa), fa)),
        )
        suite.check_unsat(
            f"{sort_name}_neg_mul_neg",
            z3.Not(
                fp_obs_eq(
                    z3.fpMul(z3.RNE(), -fa, -fb),
                    z3.fpMul(z3.RNE(), fa, fb),
                )
            ),
            timeout_ms=30000,
        )
        suite.check_unsat(
            f"{sort_name}_neg_mul_swap",
            z3.Not(
                fp_obs_eq(
                    z3.fpMul(z3.RNE(), -fa, fb),
                    z3.fpMul(z3.RNE(), fa, -fb),
                )
            ),
            timeout_ms=30000,
        )


def run() -> SmtSuite:
    t0 = time.monotonic()
    suite = SmtSuite("rewrites")
    verify_algebraic_rules(suite)
    verify_bitwise_rules(suite)
    verify_conversion_and_proven_convert(suite)
    verify_verifier_rules(suite)
    suite.summarize(time.monotonic() - t0)
    return suite


if __name__ == "__main__":
    from smt_common import self_check_primitives

    self_check_primitives()
    run()
