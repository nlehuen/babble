package org.babblelang.ir.egraph;

import org.babblelang.analysis.model.PrimitiveKind;

/**
 * Shared pure {@link ENode} constant folding for cyclic {@link EGraph} and acyclic {@link AeGraph}
 * ({@code BIP057-D1}).
 *
 * <p>Covers arithmetic ({@code int}, {@code long}, {@code float}, {@code double}), floored {@code
 * //} and {@code mod}, boolean logic and total-order comparisons ({@code Float.compare}/{@code
 * Double.compare}), bounded string concatenation, {@code BIP051-I0} bitwise and shift operations
 * (with exact JVM/Babble shift-count masking {@code & 31}/{@code & 63}), and constant numeric
 * {@code CONVERT}/{@code WIDEN} folds.
 */
public final class ENodeConstFolder {
    public static final int MAX_FOLDED_STRING_LENGTH = 4096;

    private ENodeConstFolder() {}

    /**
     * Attempts to constant-fold {@code node} using the known constants in {@code view}. Returns the
     * folded {@link ENode.Op#CONST} e-node, or {@code null} if {@code node} cannot be folded.
     */
    public static ENode tryFold(EGraphView view, ENode node) {
        int n = node.arity();
        if (n == 0 || n > 2 || !isFoldableOp(node.op())) {
            return null;
        }
        ENode c0 = view.constantOf(node.child(0));
        if (c0 == null) {
            return null;
        }
        if (n == 1) {
            return foldUnary(node, c0);
        }
        ENode c1 = view.constantOf(node.child(1));
        if (c1 == null) {
            return null;
        }
        return foldBinary(node, c0, c1);
    }

    private static boolean isFoldableOp(ENode.Op op) {
        return switch (op) {
            case NEG,
                    NOT,
                    BIT_NOT,
                    CONVERT,
                    WIDEN,
                    ADD,
                    SUB,
                    MUL,
                    DIV,
                    FLOOR_DIV,
                    MOD,
                    BIT_AND,
                    BIT_OR,
                    BIT_XOR,
                    SHL,
                    SHR,
                    USHR,
                    EQ,
                    NEQ,
                    LT,
                    LTE,
                    GT,
                    GTE,
                    AND,
                    OR,
                    STR_ADD ->
                    true;
            default -> false;
        };
    }

    private static ENode foldUnary(ENode node, ENode c0) {
        ENode.Op op = node.op();
        if (op == ENode.Op.NOT && c0.literal() instanceof Boolean b) {
            return ENode.constVal(!b, PrimitiveKind.BOOL);
        }
        if (op == ENode.Op.BIT_NOT && c0.literal() instanceof Number n) {
            Object inv =
                    switch (node.kind()) {
                        case INT -> ~n.intValue();
                        case LONG -> ~n.longValue();
                        default -> null;
                    };
            return inv != null ? ENode.constVal(inv, node.kind()) : null;
        }
        if (op == ENode.Op.NEG && c0.literal() instanceof Number n) {
            Object neg =
                    switch (node.kind()) {
                        case INT -> -n.intValue();
                        case LONG -> -n.longValue();
                        case FLOAT16 ->
                                org.babblelang.runtime.jvm.Float16.fromBits(
                                        org.babblelang.runtime.jvm.Float16.negBits(
                                                ((org.babblelang.runtime.jvm.Float16) n)
                                                        .rawBits()));
                        case BFLOAT16 ->
                                org.babblelang.runtime.jvm.BFloat16.fromBits(
                                        org.babblelang.runtime.jvm.BFloat16.negBits(
                                                ((org.babblelang.runtime.jvm.BFloat16) n)
                                                        .rawBits()));
                        case FLOAT -> -n.floatValue();
                        case DOUBLE -> -n.doubleValue();
                        default -> null;
                    };
            return neg != null ? ENode.constVal(neg, node.kind()) : null;
        }
        if (op == ENode.Op.CONVERT || op == ENode.Op.WIDEN) {
            return foldConvertOrWiden(node.kind(), c0);
        }
        return null;
    }

    private static ENode foldConvertOrWiden(PrimitiveKind targetKind, ENode c0) {
        if (!targetKind.isPrimitive()) {
            return null;
        }
        Object v = c0.literal();
        if (targetKind == PrimitiveKind.BOOL && v instanceof Boolean b) {
            return ENode.constVal(b, PrimitiveKind.BOOL);
        }
        if (targetKind == PrimitiveKind.CHAR && v instanceof Character ch) {
            return ENode.constVal(ch, PrimitiveKind.CHAR);
        }
        if (v instanceof Number n) {
            Object conv =
                    switch (targetKind) {
                        case BYTE -> n.byteValue();
                        case SHORT -> n.shortValue();
                        case INT -> n.intValue();
                        case LONG -> n.longValue();
                        case FLOAT16 ->
                                n instanceof org.babblelang.runtime.jvm.Float16 f16
                                        ? f16
                                        : n instanceof Float f
                                                ? org.babblelang.runtime.jvm.Float16.fromFloat(f)
                                                : org.babblelang.runtime.jvm.Float16.fromDouble(
                                                        n.doubleValue());
                        case BFLOAT16 ->
                                n instanceof org.babblelang.runtime.jvm.BFloat16 bf16
                                        ? bf16
                                        : n instanceof Float f
                                                ? org.babblelang.runtime.jvm.BFloat16.fromFloat(f)
                                                : org.babblelang.runtime.jvm.BFloat16.fromDouble(
                                                        n.doubleValue());
                        case FLOAT -> n.floatValue();
                        case DOUBLE -> n.doubleValue();
                        default -> null;
                    };
            return conv != null ? ENode.constVal(conv, targetKind) : null;
        }
        return null;
    }

    private static ENode foldBinary(ENode node, ENode c0, ENode c1) {
        ENode.Op op = node.op();
        if (op == ENode.Op.STR_ADD
                && c0.literal() instanceof String s0
                && c1.literal() instanceof String s1) {
            if (s0.length() + s1.length() <= MAX_FOLDED_STRING_LENGTH) {
                return ENode.constVal(s0 + s1, PrimitiveKind.NONE);
            }
            return null;
        }
        if ((op == ENode.Op.AND
                        || op == ENode.Op.OR
                        || (node.kind() == PrimitiveKind.BOOL
                                && (op == ENode.Op.BIT_AND
                                        || op == ENode.Op.BIT_OR
                                        || op == ENode.Op.BIT_XOR)))
                && c0.literal() instanceof Boolean b0
                && c1.literal() instanceof Boolean b1) {
            boolean res =
                    switch (op) {
                        case AND, BIT_AND -> b0 && b1;
                        case OR, BIT_OR -> b0 || b1;
                        case BIT_XOR -> b0 ^ b1;
                        default -> throw new IllegalStateException();
                    };
            return ENode.constVal(res, PrimitiveKind.BOOL);
        }
        if (op == ENode.Op.EQ
                || op == ENode.Op.NEQ
                || op == ENode.Op.LT
                || op == ENode.Op.LTE
                || op == ENode.Op.GT
                || op == ENode.Op.GTE) {
            return foldComparison(op, c0, c1);
        }
        if (!(c0.literal() instanceof Number n0) || !(c1.literal() instanceof Number n1)) {
            return null;
        }
        PrimitiveKind rk = node.kind();
        Object res =
                switch (rk) {
                    case INT ->
                            switch (op) {
                                case ADD -> n0.intValue() + n1.intValue();
                                case SUB -> n0.intValue() - n1.intValue();
                                case MUL -> n0.intValue() * n1.intValue();
                                case FLOOR_DIV ->
                                        n1.intValue() != 0
                                                ? Math.floorDiv(n0.intValue(), n1.intValue())
                                                : null;
                                case MOD ->
                                        n1.intValue() != 0
                                                ? Math.floorMod(n0.intValue(), n1.intValue())
                                                : null;
                                case BIT_AND -> n0.intValue() & n1.intValue();
                                case BIT_OR -> n0.intValue() | n1.intValue();
                                case BIT_XOR -> n0.intValue() ^ n1.intValue();
                                case SHL -> n0.intValue() << n1.intValue();
                                case SHR -> n0.intValue() >> n1.intValue();
                                case USHR -> n0.intValue() >>> n1.intValue();
                                default -> null;
                            };
                    case LONG ->
                            switch (op) {
                                case ADD -> n0.longValue() + n1.longValue();
                                case SUB -> n0.longValue() - n1.longValue();
                                case MUL -> n0.longValue() * n1.longValue();
                                case FLOOR_DIV ->
                                        n1.longValue() != 0L
                                                ? Math.floorDiv(n0.longValue(), n1.longValue())
                                                : null;
                                case MOD ->
                                        n1.longValue() != 0L
                                                ? Math.floorMod(n0.longValue(), n1.longValue())
                                                : null;
                                case BIT_AND -> n0.longValue() & n1.longValue();
                                case BIT_OR -> n0.longValue() | n1.longValue();
                                case BIT_XOR -> n0.longValue() ^ n1.longValue();
                                case SHL -> n0.longValue() << n1.intValue();
                                case SHR -> n0.longValue() >> n1.intValue();
                                case USHR -> n0.longValue() >>> n1.intValue();
                                default -> null;
                            };
                    case FLOAT16 -> {
                        short a =
                                n0 instanceof org.babblelang.runtime.jvm.Float16 f
                                        ? f.rawBits()
                                        : org.babblelang.runtime.jvm.Float16.fromFloatBits(
                                                n0.floatValue());
                        short b =
                                n1 instanceof org.babblelang.runtime.jvm.Float16 f
                                        ? f.rawBits()
                                        : org.babblelang.runtime.jvm.Float16.fromFloatBits(
                                                n1.floatValue());
                        yield switch (op) {
                            case ADD ->
                                    org.babblelang.runtime.jvm.Float16.fromBits(
                                            org.babblelang.runtime.jvm.Float16.addBits(a, b));
                            case SUB ->
                                    org.babblelang.runtime.jvm.Float16.fromBits(
                                            org.babblelang.runtime.jvm.Float16.subBits(a, b));
                            case MUL ->
                                    org.babblelang.runtime.jvm.Float16.fromBits(
                                            org.babblelang.runtime.jvm.Float16.mulBits(a, b));
                            case DIV ->
                                    org.babblelang.runtime.jvm.Float16.fromBits(
                                            org.babblelang.runtime.jvm.Float16.divBits(a, b));
                            default -> null;
                        };
                    }
                    case BFLOAT16 -> {
                        short a =
                                n0 instanceof org.babblelang.runtime.jvm.BFloat16 bf
                                        ? bf.rawBits()
                                        : org.babblelang.runtime.jvm.BFloat16.fromFloatBits(
                                                n0.floatValue());
                        short b =
                                n1 instanceof org.babblelang.runtime.jvm.BFloat16 bf
                                        ? bf.rawBits()
                                        : org.babblelang.runtime.jvm.BFloat16.fromFloatBits(
                                                n1.floatValue());
                        yield switch (op) {
                            case ADD ->
                                    org.babblelang.runtime.jvm.BFloat16.fromBits(
                                            org.babblelang.runtime.jvm.BFloat16.addBits(a, b));
                            case SUB ->
                                    org.babblelang.runtime.jvm.BFloat16.fromBits(
                                            org.babblelang.runtime.jvm.BFloat16.subBits(a, b));
                            case MUL ->
                                    org.babblelang.runtime.jvm.BFloat16.fromBits(
                                            org.babblelang.runtime.jvm.BFloat16.mulBits(a, b));
                            case DIV ->
                                    org.babblelang.runtime.jvm.BFloat16.fromBits(
                                            org.babblelang.runtime.jvm.BFloat16.divBits(a, b));
                            default -> null;
                        };
                    }
                    case FLOAT ->
                            switch (op) {
                                case ADD -> n0.floatValue() + n1.floatValue();
                                case SUB -> n0.floatValue() - n1.floatValue();
                                case MUL -> n0.floatValue() * n1.floatValue();
                                case DIV -> n0.floatValue() / n1.floatValue();
                                default -> null;
                            };
                    case DOUBLE ->
                            switch (op) {
                                case ADD -> n0.doubleValue() + n1.doubleValue();
                                case SUB -> n0.doubleValue() - n1.doubleValue();
                                case MUL -> n0.doubleValue() * n1.doubleValue();
                                case DIV -> n0.doubleValue() / n1.doubleValue();
                                default -> null;
                            };
                    default -> null;
                };
        return res != null ? ENode.constVal(res, rk) : null;
    }

    private static ENode foldComparison(ENode.Op op, ENode c0, ENode c1) {
        if (c0.kind() == PrimitiveKind.BOOL
                && c1.kind() == PrimitiveKind.BOOL
                && c0.literal() instanceof Boolean b0
                && c1.literal() instanceof Boolean b1) {
            if (op == ENode.Op.EQ) {
                return ENode.constVal(b0.booleanValue() == b1.booleanValue(), PrimitiveKind.BOOL);
            }
            if (op == ENode.Op.NEQ) {
                return ENode.constVal(b0.booleanValue() != b1.booleanValue(), PrimitiveKind.BOOL);
            }
            return null;
        }
        if (c0.literal() instanceof String s0 && c1.literal() instanceof String s1) {
            if (op == ENode.Op.EQ) {
                return ENode.constVal(s0.equals(s1), PrimitiveKind.BOOL);
            }
            if (op == ENode.Op.NEQ) {
                return ENode.constVal(!s0.equals(s1), PrimitiveKind.BOOL);
            }
            return null;
        }
        boolean res;
        if (c0.kind() == PrimitiveKind.CHAR
                && c1.kind() == PrimitiveKind.CHAR
                && c0.literal() instanceof Character ch0
                && c1.literal() instanceof Character ch1) {
            int cmp = Character.compare(ch0, ch1);
            res = compareResult(op, cmp);
        } else if (c0.literal() instanceof Number n0 && c1.literal() instanceof Number n1) {
            PrimitiveKind common = PrimitiveKind.comparisonKind(c0.kind(), c1.kind());
            if (common == PrimitiveKind.FLOAT) {
                float f0 = n0.floatValue();
                float f1 = n1.floatValue();
                res =
                        switch (op) {
                            case LT -> f0 < f1;
                            case LTE -> f0 <= f1;
                            case EQ -> f0 == f1;
                            case NEQ -> f0 != f1;
                            case GTE -> f0 >= f1;
                            case GT -> f0 > f1;
                            default -> throw new IllegalStateException();
                        };
            } else if (common == PrimitiveKind.DOUBLE) {
                double d0 = n0.doubleValue();
                double d1 = n1.doubleValue();
                res =
                        switch (op) {
                            case LT -> d0 < d1;
                            case LTE -> d0 <= d1;
                            case EQ -> d0 == d1;
                            case NEQ -> d0 != d1;
                            case GTE -> d0 >= d1;
                            case GT -> d0 > d1;
                            default -> throw new IllegalStateException();
                        };
            } else {
                int cmp =
                        switch (common) {
                            case BYTE, SHORT, INT -> Integer.compare(n0.intValue(), n1.intValue());
                            case LONG -> Long.compare(n0.longValue(), n1.longValue());
                            default -> Integer.MIN_VALUE;
                        };
                if (cmp == Integer.MIN_VALUE
                        && common != PrimitiveKind.BYTE
                        && common != PrimitiveKind.SHORT
                        && common != PrimitiveKind.INT
                        && common != PrimitiveKind.LONG) {
                    return null;
                }
                res = compareResult(op, cmp);
            }
        } else {
            return null;
        }
        return ENode.constVal(res, PrimitiveKind.BOOL);
    }

    private static boolean compareResult(ENode.Op op, int cmp) {
        return switch (op) {
            case LT -> cmp < 0;
            case LTE -> cmp <= 0;
            case EQ -> cmp == 0;
            case NEQ -> cmp != 0;
            case GTE -> cmp >= 0;
            case GT -> cmp > 0;
            default -> throw new IllegalStateException();
        };
    }
}
