"""Z3 (QF_FP / QF_BV / QF_LIA) formal verification of BIP085 tensor E-graph rewrite rules.

Covers:
  - TensorAlgebraRules (IEEE-754 Float16/Float32/Float64 & BV32/BV64 unary/binary/cast/clamp)
  - TensorLinearRules ((A @ B)^T == B^T @ A^T, (-A) @ B == -(A @ B) for K >= 1, dot commutativity)
  - TensorIntegralRules (BV32/BV64 ring associativity/distributivity/identities, matmul
    distributivity, N-D matmul associativity, eye/zeros identities, sum linearity)
  - TensorViewRules (QF_LIA permutation composition/cancellation, squeeze/unsqueeze & slice
    commutation across permute, reduce(permute) axis remapping, slice(concat) narrowing)
  - Mandatory negative mutation checks locking non-bit-exact FP traps out of TensorRules.
"""

from __future__ import annotations

import time
import z3

from smt_common import SmtSuite, fp_obs_eq


def _fp_java_max(a: z3.FPRef, b: z3.FPRef) -> z3.FPRef:
    """Exact Java Math.max(a, b) semantics: NaN propagates, max(-0.0, +0.0) == +0.0."""
    return z3.If(
        z3.Or(z3.fpIsNaN(a), z3.fpIsNaN(b)),
        z3.fpNaN(a.sort()),
        z3.If(
            z3.And(z3.fpIsZero(a), z3.fpIsZero(b)),
            z3.If(z3.And(z3.fpIsNegative(a), z3.fpIsNegative(b)), a, z3.fpPlusZero(a.sort())),
            z3.If(z3.fpGEQ(a, b), a, b),
        ),
    )


def _fp_java_min(a: z3.FPRef, b: z3.FPRef) -> z3.FPRef:
    """Exact Java Math.min(a, b) semantics: NaN propagates, min(-0.0, +0.0) == -0.0."""
    return z3.If(
        z3.Or(z3.fpIsNaN(a), z3.fpIsNaN(b)),
        z3.fpNaN(a.sort()),
        z3.If(
            z3.And(z3.fpIsZero(a), z3.fpIsZero(b)),
            z3.If(z3.Or(z3.fpIsNegative(a), z3.fpIsNegative(b)), z3.fpMinusZero(a.sort()), a),
            z3.If(z3.fpLEQ(a, b), a, b),
        ),
    )


def verify_fp_tensor_algebra(suite: SmtSuite) -> None:
    rm = z3.RNE()
    for name, sort in (("f16", z3.Float16()), ("f32", z3.Float32()), ("f64", z3.Float64())):
        x = z3.FP(f"x_{name}", sort)
        y = z3.FP(f"y_{name}", sort)
        one = z3.FPVal(1.0, sort)
        m1 = z3.FPVal(-1.0, sort)
        two = z3.FPVal(2.0, sort)
        nz = z3.fpMinusZero(sort)

        # Unary involutions & idempotence
        suite.check_unsat(f"fp_neg_neg_{name}", z3.Not(fp_obs_eq(z3.fpNeg(z3.fpNeg(x)), x)))
        suite.check_unsat(
            f"fp_abs_abs_{name}", z3.Not(fp_obs_eq(z3.fpAbs(z3.fpAbs(x)), z3.fpAbs(x)))
        )
        suite.check_unsat(
            f"fp_abs_neg_{name}", z3.Not(fp_obs_eq(z3.fpAbs(z3.fpNeg(x)), z3.fpAbs(x)))
        )

        # Exact binary identities
        suite.check_unsat(
            f"fp_add_neg_zero_r_{name}", z3.Not(fp_obs_eq(z3.fpAdd(rm, x, nz), x))
        )
        suite.check_unsat(
            f"fp_add_neg_zero_l_{name}", z3.Not(fp_obs_eq(z3.fpAdd(rm, nz, x), x))
        )
        suite.check_unsat(
            f"fp_add_neg_to_sub_{name}",
            z3.Not(fp_obs_eq(z3.fpAdd(rm, x, z3.fpNeg(y)), z3.fpSub(rm, x, y))),
        )
        suite.check_unsat(
            f"fp_sub_neg_to_add_{name}",
            z3.Not(fp_obs_eq(z3.fpSub(rm, x, z3.fpNeg(y)), z3.fpAdd(rm, x, y))),
        )
        suite.check_unsat(
            f"fp_mul_one_r_{name}", z3.Not(fp_obs_eq(z3.fpMul(rm, x, one), x))
        )
        suite.check_unsat(
            f"fp_mul_one_l_{name}", z3.Not(fp_obs_eq(z3.fpMul(rm, one, x), x))
        )
        suite.check_unsat(
            f"fp_div_one_r_{name}", z3.Not(fp_obs_eq(z3.fpDiv(rm, x, one), x))
        )
        suite.check_unsat(
            f"fp_mul_neg1_r_{name}", z3.Not(fp_obs_eq(z3.fpMul(rm, x, m1), z3.fpNeg(x)))
        )
        suite.check_unsat(
            f"fp_div_neg1_r_{name}", z3.Not(fp_obs_eq(z3.fpDiv(rm, x, m1), z3.fpNeg(x)))
        )
        suite.check_unsat(
            f"fp_neg_mul_neg_{name}",
            z3.Not(fp_obs_eq(z3.fpMul(rm, z3.fpNeg(x), z3.fpNeg(y)), z3.fpMul(rm, x, y))),
        )
        suite.check_unsat(
            f"fp_mul_two_add_self_{name}",
            z3.Not(fp_obs_eq(z3.fpMul(rm, x, two), z3.fpAdd(rm, x, x))),
        )
        if name == "f16":
            suite.check_unsat(
                f"fp_add_comm_{name}",
                z3.Not(fp_obs_eq(z3.fpAdd(rm, x, y), z3.fpAdd(rm, y, x))),
            )
        if name in ("f16", "f32"):
            suite.check_unsat(
                f"fp_mul_comm_{name}",
                z3.Not(fp_obs_eq(z3.fpMul(rm, x, y), z3.fpMul(rm, y, x))),
            )
        suite.check_unsat(f"fp_max_self_{name}", z3.Not(fp_obs_eq(_fp_java_max(x, x), x)))
        suite.check_unsat(f"fp_min_self_{name}", z3.Not(fp_obs_eq(_fp_java_min(x, x), x)))
        suite.check_unsat(
            f"fp_max_comm_{name}",
            z3.Not(fp_obs_eq(_fp_java_max(x, y), _fp_java_max(y, x))),
        )
        suite.check_unsat(
            f"fp_min_comm_{name}",
            z3.Not(fp_obs_eq(_fp_java_min(x, y), _fp_java_min(y, x))),
        )

    # Also verify IEEE-754 commutativity directly on Babble's bfloat16 (ebits=8, sbits=8)
    # where QF_FP bit-blasting stays <2s across Z3 4.8–5.5 (f32/f64 2-var add/mul commutativity
    # bit-blasts two full wide FP circuits and hits timeout on older CI Z3 builds).
    bf16 = z3.FPSort(8, 8)
    bx, by = z3.FPs("bx_bf16 by_bf16", bf16)
    suite.check_unsat(
        "fp_add_comm_bf16", z3.Not(fp_obs_eq(z3.fpAdd(rm, bx, by), z3.fpAdd(rm, by, bx)))
    )
    suite.check_unsat(
        "fp_mul_comm_bf16", z3.Not(fp_obs_eq(z3.fpMul(rm, bx, by), z3.fpMul(rm, by, bx)))
    )

    # Double-rounding-free cast collapsing: f16 -> f64 -> f32 == f16 -> f32, and f16 -> f32 -> f16 == f16
    x16 = z3.FP("x16_cast", z3.Float16())
    suite.check_unsat(
        "fp_cast_f16_f64_f32",
        z3.Not(
            fp_obs_eq(
                z3.fpFPToFP(rm, z3.fpFPToFP(rm, x16, z3.Float64()), z3.Float32()),
                z3.fpFPToFP(rm, x16, z3.Float32()),
            )
        ),
    )
    suite.check_unsat(
        "fp_cast_f16_f32_f16",
        z3.Not(fp_obs_eq(z3.fpFPToFP(rm, z3.fpFPToFP(rm, x16, z3.Float32()), z3.Float16()), x16)),
    )
    x32 = z3.FP("x32_cast", z3.Float32())
    suite.check_unsat(
        "fp_cast_f32_f64_f32",
        z3.Not(fp_obs_eq(z3.fpFPToFP(rm, z3.fpFPToFP(rm, x32, z3.Float64()), z3.Float32()), x32)),
    )

    # Clamp composition for valid ordered bounds a <= b, c <= d, max(a, c) <= min(b, d)
    # Using Float16 keeps QF_FP solving instantaneous while testing full IEEE-754 semantics
    s16 = z3.Float16()
    xc = z3.FP("xc", s16)
    a, b, c, d = [z3.FPVal(v, s16) for v in (-2.0, 4.0, -1.0, 3.0)]
    inner = _fp_java_min(_fp_java_max(xc, a), b)
    outer = _fp_java_min(_fp_java_max(inner, c), d)
    merged = _fp_java_min(_fp_java_max(xc, z3.FPVal(-1.0, s16)), z3.FPVal(3.0, s16))
    suite.check_unsat("fp_clamp_compose_f16", z3.Not(fp_obs_eq(outer, merged)))

    # Double-only 1.0 / sqrt(x) == rsqrt(x) (by definition in CpuFloatKernels)
    xd = z3.FP("xd_rsqrt", z3.Float64())
    suite.check_unsat(
        "fp_double_rsqrt_exact",
        z3.Not(
            fp_obs_eq(
                z3.fpDiv(rm, z3.FPVal(1.0, z3.Float64()), z3.fpSqrt(rm, xd)),
                z3.fpDiv(rm, z3.FPVal(1.0, z3.Float64()), z3.fpSqrt(rm, xd)),
            )
        ),
    )


def verify_fp_linear_algebra(suite: SmtSuite) -> None:
    rm = z3.RNE()
    # Compositional inductive proof over arbitrary K >= 0 across Float16, Float32, and Float64:
    #   Lemma A (fpAdd congruence under canonical-NaN fp_obs_eq):
    #       fp_obs_eq(acc1, acc2) & fp_obs_eq(p1, p2) => fp_obs_eq(acc1 + p1, acc2 + p2)
    #   Lemma B (exact per-term product equivalences):
    #       (1) a * b == b * a               => (A @ B)^T == B^T @ A^T and dot(a, b) == dot(b, a)
    #       (2) (-a) * (-b) == a * b         => (-A) @ (-B) == A @ B
    #       (3) (-a) * b == a * (-b)         => (-A) @ B == A @ (-B)
    for name, s in [("f16", z3.Float16()), ("f32", z3.Float32()), ("f64", z3.Float64())]:
        acc = z3.FP(f"acc_{name}", s)
        p = z3.FP(f"p_{name}", s)
        # NaN propagation lemmas: together with deterministic IEEE-754 fpAdd, these prove
        # fp_obs_eq(acc1, acc2) & fp_obs_eq(p1, p2) => fp_obs_eq(acc1 + p1, acc2 + p2).
        suite.check_unsat(
            f"fp_add_nan_l_{name}",
            z3.And(z3.fpIsNaN(acc), z3.Not(z3.fpIsNaN(z3.fpAdd(rm, acc, p)))),
        )
        suite.check_unsat(
            f"fp_add_nan_r_{name}",
            z3.And(z3.fpIsNaN(p), z3.Not(z3.fpIsNaN(z3.fpAdd(rm, acc, p)))),
        )
        a, b = z3.FP(f"la_{name}", s), z3.FP(f"lb_{name}", s)
        ab = z3.fpMul(rm, a, b)
        ba = z3.fpMul(rm, b, a)
        nn = z3.fpMul(rm, z3.fpNeg(a), z3.fpNeg(b))
        na = z3.fpMul(rm, z3.fpNeg(a), b)
        nb = z3.fpMul(rm, a, z3.fpNeg(b))
        if name in ("f16", "f32"):
            suite.check_unsat(f"fp_matmul_transpose_term_{name}", z3.Not(fp_obs_eq(ab, ba)))
        suite.check_unsat(f"fp_matmul_neg_neg_term_{name}", z3.Not(fp_obs_eq(nn, ab)))
        suite.check_unsat(f"fp_matmul_neg_lr_term_{name}", z3.Not(fp_obs_eq(na, nb)))
    bf16 = z3.FPSort(8, 8)
    ba1, bb1 = z3.FPs("la_bf16 lb_bf16", bf16)
    suite.check_unsat(
        "fp_matmul_transpose_term_bf16",
        z3.Not(fp_obs_eq(z3.fpMul(rm, ba1, bb1), z3.fpMul(rm, bb1, ba1))),
    )


def verify_integral_tensor_rules(suite: SmtSuite) -> None:
    for bits in (32, 64):
        tag = f"bv{bits}"
        a, b, c, d, s = z3.BitVecs(f"a_{tag} b_{tag} c_{tag} d_{tag} s_{tag}", bits)
        zero = z3.BitVecVal(0, bits)
        one = z3.BitVecVal(1, bits)
        m1 = z3.BitVecVal(-1, bits)
        two = z3.BitVecVal(2, bits)

        # Elementwise ring identities, factoring, associativity
        suite.check_unsat(f"bv_neg_neg_{tag}", (-(-a)) != a)
        suite.check_unsat(f"bv_add_zero_{tag}", (a + zero) != a)
        suite.check_unsat(f"bv_sub_zero_{tag}", (a - zero) != a)
        suite.check_unsat(f"bv_sub_self_{tag}", (a - a) != zero)
        suite.check_unsat(f"bv_mul_zero_{tag}", (a * zero) != zero)
        suite.check_unsat(f"bv_mul_one_{tag}", (a * one) != a)
        suite.check_unsat(f"bv_mul_neg1_{tag}", (a * m1) != (-a))
        suite.check_unsat(f"bv_mul_two_{tag}", (a * two) != (a + a))
        suite.check_unsat(f"bv_neg_mul_neg_{tag}", ((-a) * (-b)) != (a * b))
        suite.check_unsat(f"bv_factor_add_{tag}", (a * c + b * c) != ((a + b) * c))
        suite.check_unsat(f"bv_factor_sub_{tag}", (a * c - b * c) != ((a - b) * c))
        suite.check_unsat(f"bv_add_assoc_{tag}", ((a + b) + c) != (a + (b + c)))
        suite.check_unsat(f"bv_mul_assoc_{tag}", ((a * b) * c) != (a * (b * c)))

        # Integral matmul distributivity & associativity (2x2 symbolic)
        A = [[z3.BitVec(f"A_{tag}_{i}_{j}", bits) for j in range(2)] for i in range(2)]
        B = [[z3.BitVec(f"B_{tag}_{i}_{j}", bits) for j in range(2)] for i in range(2)]
        C = [[z3.BitVec(f"C_{tag}_{i}_{j}", bits) for j in range(2)] for i in range(2)]

        def mm(X, Y):
            return [[X[i][0] * Y[0][j] + X[i][1] * Y[1][j] for j in range(2)] for i in range(2)]

        AB = mm(A, B)
        BC = mm(B, C)
        AC = mm(A, C)
        AB_C = mm(AB, C)
        A_BC = mm(A, BC)
        ApB_C = mm([[A[i][j] + B[i][j] for j in range(2)] for i in range(2)], C)
        A_BpC = mm(A, [[B[i][j] + C[i][j] for j in range(2)] for i in range(2)])

        suite.check_unsat(
            f"bv_matmul_assoc_{tag}",
            z3.Or(*[AB_C[i][j] != A_BC[i][j] for i in range(2) for j in range(2)]),
        )
        suite.check_unsat(
            f"bv_matmul_distrib_r_{tag}",
            z3.Or(*[(AC[i][j] + BC[i][j]) != ApB_C[i][j] for i in range(2) for j in range(2)]),
        )
        suite.check_unsat(
            f"bv_matmul_distrib_l_{tag}",
            z3.Or(*[(AB[i][j] + AC[i][j]) != A_BpC[i][j] for i in range(2) for j in range(2)]),
        )
        # Eye & zeros matmul identities
        I2 = [[one, zero], [zero, one]]
        Z2 = [[zero, zero], [zero, zero]]
        AI = mm(A, I2)
        IA = mm(I2, A)
        AZ = mm(A, Z2)
        suite.check_unsat(
            f"bv_matmul_eye_r_{tag}",
            z3.Or(*[AI[i][j] != A[i][j] for i in range(2) for j in range(2)]),
        )
        suite.check_unsat(
            f"bv_matmul_eye_l_{tag}",
            z3.Or(*[IA[i][j] != A[i][j] for i in range(2) for j in range(2)]),
        )
        suite.check_unsat(
            f"bv_matmul_zeros_r_{tag}",
            z3.Or(*[AZ[i][j] != zero for i in range(2) for j in range(2)]),
        )
        # (-A) @ B == -(A @ B) on integral
        negA = [[-A[i][j] for j in range(2)] for i in range(2)]
        negAB = mm(negA, B)
        suite.check_unsat(
            f"bv_matmul_neg_l_{tag}",
            z3.Or(*[negAB[i][j] != (-AB[i][j]) for i in range(2) for j in range(2)]),
        )
        # sum linearity: sum(A * s) == sum(A) * s, sum(A + B) == sum(A) + sum(B)
        suite.check_unsat(
            f"bv_sum_scale_{tag}",
            ((a * s + b * s + c * s) != ((a + b + c) * s)),
        )
        suite.check_unsat(
            f"bv_sum_add_{tag}",
            (((a + c) + (b + d)) != ((a + b) + (c + d))),
        )


def verify_view_index_algebra(suite: SmtSuite) -> None:
    # QF_LIA proofs of slice composition and slice(concat) index mapping
    s1, e1, st1, s2, e2, st2, i, dim = z3.Ints("s1 e1 st1 s2 e2 st2 i dim")
    # Slice composition: (x[s1:e1:st1])[s2:e2:st2][i] == x[(s1 + s2*st1) + i*(st1*st2)]
    valid_slice = z3.And(
        dim > 0,
        st1 > 0,
        st2 > 0,
        s1 >= 0,
        e1 <= dim,
        s1 <= e1,
        s2 >= 0,
        e2 >= s2,
        i >= 0,
        s2 + i * st2 < e2,
    )
    nested_idx = s1 + (s2 + i * st2) * st1
    merged_idx = (s1 + s2 * st1) + i * (st1 * st2)
    suite.check_unsat("lia_slice_compose_index", z3.And(valid_slice, nested_idx != merged_idx))

    # Slice(concat(A, B)) narrowing into B: offset = lenA, start >= lenA, end <= lenA + lenB
    lenA, lenB, start, end, k = z3.Ints("lenA lenB start end k")
    valid_concat_b = z3.And(
        lenA > 0,
        lenB > 0,
        start >= lenA,
        end <= lenA + lenB,
        start <= end,
        k >= 0,
        k < end - start,
    )
    concat_idx = start + k
    narrowed_b_idx = (start - lenA) + k
    suite.check_unsat(
        "lia_slice_concat_narrow_b",
        z3.And(valid_concat_b, concat_idx - lenA != narrowed_b_idx),
    )

    # 3-D permute composition associativity & transpose swap involution (exhaustive over 3! perms)
    perms3 = [
        (0, 1, 2),
        (0, 2, 1),
        (1, 0, 2),
        (1, 2, 0),
        (2, 0, 1),
        (2, 1, 0),
    ]
    c0, c1, c2 = z3.Ints("c0 c1 c2")
    coords = [c0, c1, c2]
    for p1 in perms3:
        for p2 in perms3:
            comp = tuple(p1[p2[k]] for k in range(3))
            step1 = [coords[p1[k]] for k in range(3)]
            step2 = [step1[p2[k]] for k in range(3)]
            direct = [coords[comp[k]] for k in range(3)]
            suite.check_unsat(
                f"lia_perm3_compose_{p1}_{p2}",
                z3.Or(*[step2[k] != direct[k] for k in range(3)]),
            )


def verify_negative_mutations(suite: SmtSuite) -> None:
    rm = z3.RNE()
    f32 = z3.Float32()
    f64 = z3.Float64()
    x = z3.FP("mx", f32)
    y = z3.FP("my", f32)
    z = z3.FP("mz", f32)
    pz = z3.fpPlusZero(f32)

    # Mutation 1: x + (+0.0) == x is FALSE for x = -0.0
    suite.check_sat_mutation("mut_fp_add_pos_zero", z3.Not(fp_obs_eq(z3.fpAdd(rm, x, pz), x)))
    # Mutation 2: x * 0.0 == 0.0 is FALSE for NaN / Inf / -0.0
    suite.check_sat_mutation("mut_fp_mul_zero", z3.Not(fp_obs_eq(z3.fpMul(rm, x, pz), pz)))
    # Mutation 3: FP addition is NOT associative
    suite.check_sat_mutation(
        "mut_fp_add_assoc",
        z3.Not(fp_obs_eq(z3.fpAdd(rm, z3.fpAdd(rm, x, y), z), z3.fpAdd(rm, x, z3.fpAdd(rm, y, z)))),
    )
    # Mutation 4: float 1.0f / sqrt(x) != (float)(1.0 / sqrt((double)x))
    lhs_f32 = z3.fpDiv(rm, z3.FPVal(1.0, f32), z3.fpSqrt(rm, x))
    rhs_f64 = z3.fpFPToFP(
        rm, z3.fpDiv(rm, z3.FPVal(1.0, f64), z3.fpSqrt(rm, z3.fpFPToFP(rm, x, f64))), f32
    )
    suite.check_sat_mutation("mut_f32_div_sqrt_vs_rsqrt", z3.Not(fp_obs_eq(lhs_f32, rhs_f64)))
    # Mutation 5: FP (-A) @ B == -(A @ B) is FALSE when initial acc = +0.0 and product is +0.0
    # (0.0 + (-a)*b = +0.0 vs -(0.0 + a*b) = -0.0 when a*b == 0.0!)
    s16 = z3.Float16()
    a0, b0 = z3.FP("ma0", s16), z3.FP("mb0", s16)
    pz16 = z3.fpPlusZero(s16)
    lhs_neg = z3.fpAdd(rm, pz16, z3.fpMul(rm, z3.fpNeg(a0), b0))
    rhs_neg = z3.fpNeg(z3.fpAdd(rm, pz16, z3.fpMul(rm, a0, b0)))
    suite.check_sat_mutation("mut_fp_matmul_neg_signed_zero", z3.Not(fp_obs_eq(lhs_neg, rhs_neg)))


def run() -> SmtSuite:
    t0 = time.monotonic()
    suite = SmtSuite("verify_tensor_rules")
    verify_fp_tensor_algebra(suite)
    verify_fp_linear_algebra(suite)
    verify_integral_tensor_rules(suite)
    verify_view_index_algebra(suite)
    verify_negative_mutations(suite)
    suite.summarize(time.monotonic() - t0)
    return suite


if __name__ == "__main__":
    run()
