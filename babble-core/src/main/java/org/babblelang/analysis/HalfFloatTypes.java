package org.babblelang.analysis;

import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.Type;
import org.babblelang.parser.NumericLiterals;
import org.babblelang.runtime.jvm.BFloat16;
import org.babblelang.runtime.jvm.Float16;

/**
 * Scalar DAG widening, binary promotion, range/branch joins, and half-precision literal checks for
 * {@code float16} and {@code bfloat16} ({@code BIP033-D7}).
 */
final class HalfFloatTypes {
    private HalfFloatTypes() {}

    static final String MIXED_HALF_FLOAT_ERROR =
            "Cannot mix float16 and bfloat16: convert explicitly";

    /**
     * True when one union member of {@code left} is {@code float16} and one of {@code right} is
     * {@code bfloat16} (or vice versa).
     */
    static boolean mixesFloat16AndBFloat16(Type left, Type right) {
        for (Type l : Type.membersOf(left)) {
            Type lu = Type.unrefined(l);
            for (Type r : Type.membersOf(right)) {
                Type ru = Type.unrefined(r);
                if ((lu == Type.FLOAT16 && ru == Type.BFLOAT16)
                        || (lu == Type.BFLOAT16 && ru == Type.FLOAT16)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Binary arithmetic promotion over the scalar DAG ({@code +}, {@code -}, {@code *}). */
    static Type promoteArithmetic(Type l, Type r) {
        Type lu = Type.unrefined(l);
        Type ru = Type.unrefined(r);
        if (lu == Type.FLOAT16 && ru == Type.FLOAT16) {
            return Type.FLOAT16;
        }
        if (lu == Type.BFLOAT16 && ru == Type.BFLOAT16) {
            return Type.BFLOAT16;
        }
        if (Type.isHalfFloat(lu) || Type.isHalfFloat(ru)) {
            Type other = Type.isHalfFloat(lu) ? ru : lu;
            if (!Type.isNumericScalar(other)) {
                return Type.DOUBLE;
            }
            return other == Type.DOUBLE ? Type.DOUBLE : Type.FLOAT;
        }
        int rl = Type.numericRank(l);
        int rr = Type.numericRank(r);
        if (rl < 0 || rr < 0) {
            return Type.DOUBLE;
        }
        int max = Math.max(rl, rr);
        return max <= 2 ? Type.INT : Type.numericOfRank(max);
    }

    /** Floating-point division promotion ({@code /}). */
    static Type promoteDivision(Type l, Type r) {
        Type lu = Type.unrefined(l);
        Type ru = Type.unrefined(r);
        if (lu == Type.FLOAT16 && ru == Type.FLOAT16) {
            return Type.FLOAT16;
        }
        if (lu == Type.BFLOAT16 && ru == Type.BFLOAT16) {
            return Type.BFLOAT16;
        }
        if (Type.isHalfFloat(lu) || Type.isHalfFloat(ru)) {
            Type other = Type.isHalfFloat(lu) ? ru : lu;
            if (!Type.isNumericScalar(other)) {
                return Type.DOUBLE;
            }
            return (other == Type.DOUBLE || other == Type.LONG) ? Type.DOUBLE : Type.FLOAT;
        }
        int rl = Type.numericRank(l);
        int rr = Type.numericRank(r);
        if (rl < 0 || rr < 0) {
            return Type.DOUBLE;
        }
        boolean hasFloat = (lu == Type.FLOAT || ru == Type.FLOAT);
        boolean hasWide =
                (lu == Type.DOUBLE || ru == Type.DOUBLE || lu == Type.LONG || ru == Type.LONG);
        return hasFloat && !hasWide ? Type.FLOAT : Type.DOUBLE;
    }

    /** Unary negation result for a single numeric member. */
    static Type negateMember(Type m) {
        Type mu = Type.unrefined(m);
        if (mu == Type.FLOAT16 || mu == Type.BFLOAT16) {
            return mu;
        }
        int r = Type.numericRank(mu);
        return r < 0 ? Type.DOUBLE : (r <= 2 ? Type.INT : mu);
    }

    /**
     * Join of two single numeric scalars (ignoring {@code null}) when one implicitly widens to the
     * other in the scalar DAG; returns {@code null} if unrelated (e.g. {@code float16} and {@code
     * bfloat16} or {@code float16} and {@code int}).
     */
    static Type numericWideningJoin(Type a, Type b) {
        Type ba = Type.unrefined(Type.withoutNull(a));
        Type bb = Type.unrefined(Type.withoutNull(b));
        if (!Type.isNumericScalar(ba) || !Type.isNumericScalar(bb) || ba == bb) {
            return null;
        }
        Type joined;
        if (Type.isWideningNumeric(ba, bb)) {
            joined = bb;
        } else if (Type.isWideningNumeric(bb, ba)) {
            joined = ba;
        } else {
            return null;
        }
        return (Type.containsNull(a) || Type.containsNull(b)) ? Type.nullable(joined) : joined;
    }

    /**
     * Common numeric type for range bounds ({@code a..b}) or match range patterns: always returns a
     * common supertype in the scalar DAG (promoting mixed half-floats / half-float + int to {@code
     * float} or {@code double}).
     */
    static Type.Simple commonRangeNumeric(Type a, Type b) {
        Type ua = Type.unrefined(a);
        Type ub = Type.unrefined(b);
        if (ua == ub && ua instanceof Type.Simple s) {
            return s;
        }
        if (Type.isHalfFloat(ua) || Type.isHalfFloat(ub)) {
            return (ua == Type.DOUBLE || ub == Type.DOUBLE) ? Type.DOUBLE : Type.FLOAT;
        }
        return Type.numericOfRank(Math.max(Type.numericRank(ua), Type.numericRank(ub)));
    }

    static Type checkFloat16Literal(
            TypeChecker checker, ParserRuleContext ctx, String raw, boolean negated) {
        String clean = NumericLiterals.stripUnderscores(raw.substring(0, raw.length() - 3));
        double d = Double.parseDouble(negated ? "-" + clean : clean);
        if (!NumericLiterals.fitsInFloat16(d) || Double.isInfinite(d)) {
            checker.warn(
                    "Float16 literal overflows finite range (-65504..65504): "
                            + (negated ? "-" : "")
                            + raw,
                    ctx);
        } else if (negated) {
            checker.walk.resolvedLiterals.put(ctx, Float16.fromDouble(d));
        }
        return Type.FLOAT16;
    }

    static Type checkBFloat16Literal(
            TypeChecker checker, ParserRuleContext ctx, String raw, boolean negated) {
        String clean = NumericLiterals.stripUnderscores(raw.substring(0, raw.length() - 4));
        double d = Double.parseDouble(negated ? "-" + clean : clean);
        short bits = BFloat16.fromDoubleBits(d);
        if (BFloat16.isInfiniteBits(bits)) {
            checker.warn("Out of bfloat16 range: " + (negated ? "-" : "") + raw, ctx);
        } else if (negated) {
            checker.walk.resolvedLiterals.put(ctx, BFloat16.fromBits(bits));
        }
        return Type.BFLOAT16;
    }

    /** Contextually adapts an integer literal to {@code float16} or {@code bfloat16}. */
    static Type adaptIntLiteral(
            TypeChecker checker,
            ParserRuleContext ctx,
            String digits,
            boolean negated,
            Type target) {
        String full = negated ? "-" + digits : digits;
        double d = NumericLiterals.parseExactInteger(digits, false, negated).doubleValue();
        if (target == Type.FLOAT16) {
            if (!NumericLiterals.fitsInFloat16(d) || Double.isInfinite(d)) {
                checker.warn(
                        "Float16 literal overflows finite range (-65504..65504): " + full, ctx);
            } else {
                checker.walk.resolvedLiterals.put(ctx, Float16.fromDouble(d));
            }
            return Type.FLOAT16;
        }
        short bits = BFloat16.fromDoubleBits(d);
        if (BFloat16.isInfiniteBits(bits)) {
            checker.warn("Out of bfloat16 range: " + full, ctx);
        } else {
            checker.walk.resolvedLiterals.put(ctx, BFloat16.fromBits(bits));
        }
        return Type.BFLOAT16;
    }

    /** Contextually adapts an unsuffixed double literal to {@code float16} or {@code bfloat16}. */
    static Type adaptDoubleLiteral(
            TypeChecker checker, ParserRuleContext ctx, String raw, boolean negated, Type target) {
        String full = (negated ? "-" : "") + raw;
        double d = NumericLiterals.parseDouble(raw, negated);
        if (target == Type.FLOAT16) {
            if (!NumericLiterals.fitsInFloat16(d) || Double.isInfinite(d)) {
                checker.warn(
                        "Float16 literal overflows finite range (-65504..65504): " + full, ctx);
            } else {
                checker.walk.resolvedLiterals.put(ctx, Float16.fromDouble(d));
            }
            return Type.FLOAT16;
        }
        short bits = BFloat16.fromDoubleBits(d);
        if (BFloat16.isInfiniteBits(bits)) {
            checker.warn("Out of bfloat16 range: " + full, ctx);
        } else {
            checker.walk.resolvedLiterals.put(ctx, BFloat16.fromBits(bits));
        }
        return Type.BFLOAT16;
    }

    static Type.Simple numericMeet(Type a, Type b) {
        Type ua = Type.unrefined(a);
        Type ub = Type.unrefined(b);
        if (ua == ub && ua instanceof Type.Simple s) {
            return s;
        }
        if (Type.isWideningNumeric(ua, ub) && ua instanceof Type.Simple s) {
            return s;
        }
        if (Type.isWideningNumeric(ub, ua) && ub instanceof Type.Simple s) {
            return s;
        }
        return null;
    }

    static boolean isHalfKind(PrimitiveKind k) {
        return k == PrimitiveKind.FLOAT16 || k == PrimitiveKind.BFLOAT16;
    }
}
