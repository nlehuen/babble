package org.babblelang.opt.hir;

import java.util.ArrayList;
import java.util.List;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.egraph.ENodeConstFolder;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirPattern;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.HirEffectAnalysis;
import org.babblelang.opt.HirRewriter;
import org.babblelang.runtime.jvm.Truth;

/**
 * Shared deterministic operator constant folding, zero-divisor throw folding, scalar coercion, and
 * control-flow ({@code if}/{@code match}) folding helpers for HIR optimization passes ({@link
 * HirEGraphSimplifyPass}, {@link HirSccpPass}, {@link HirAeGraphPass}; {@code BIP039-I0}, {@code
 * BIP091-D5}).
 */
final class HirConstFolder {
    private static final LoweringTargets.JavaConstructorTarget ARITH_EXN_CTOR = arithExnCtor();

    private static final PrimitiveKind[] WIDENING_KINDS = {
        PrimitiveKind.BYTE, PrimitiveKind.SHORT, PrimitiveKind.INT,
        PrimitiveKind.LONG, PrimitiveKind.FLOAT, PrimitiveKind.DOUBLE
    };

    private HirConstFolder() {}

    private static LoweringTargets.JavaConstructorTarget arithExnCtor() {
        try {
            return new LoweringTargets.JavaConstructorTarget(
                    ArithmeticException.class.getConstructor(String.class));
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException("Missing ArithmeticException(String)", e);
        }
    }

    static boolean constPatternEquals(Object a, Object b) {
        if (a == null || b == null) {
            return a == b;
        }
        if (a instanceof Number na && b instanceof Number nb) {
            if (na instanceof Double
                    || na instanceof Float
                    || nb instanceof Double
                    || nb instanceof Float) {
                return Double.compare(na.doubleValue(), nb.doubleValue()) == 0;
            }
            return na.longValue() == nb.longValue();
        }
        return a.equals(b);
    }

    static Integer compareConstScalars(Object a, Object b) {
        if (a instanceof Character ca && b instanceof Character cb) {
            return Character.compare(ca, cb);
        }
        if (a instanceof String sa && b instanceof String sb) {
            return sa.compareTo(sb);
        }
        if (a instanceof Number na && b instanceof Number nb) {
            if (na instanceof Double
                    || na instanceof Float
                    || nb instanceof Double
                    || nb instanceof Float) {
                return Double.compare(na.doubleValue(), nb.doubleValue());
            }
            return Long.compare(na.longValue(), nb.longValue());
        }
        return null;
    }

    static PrimitiveKind primitiveKindOf(Object value) {
        return switch (value) {
            case Boolean ignored -> PrimitiveKind.BOOL;
            case Byte ignored -> PrimitiveKind.BYTE;
            case Short ignored -> PrimitiveKind.SHORT;
            case Integer ignored -> PrimitiveKind.INT;
            case Long ignored -> PrimitiveKind.LONG;
            case org.babblelang.runtime.jvm.Float16 ignored -> PrimitiveKind.FLOAT16;
            case org.babblelang.runtime.jvm.BFloat16 ignored -> PrimitiveKind.BFLOAT16;
            case Float ignored -> PrimitiveKind.FLOAT;
            case Double ignored -> PrimitiveKind.DOUBLE;
            case Character ignored -> PrimitiveKind.CHAR;
            case null, default -> PrimitiveKind.NONE;
        };
    }

    static HirExpr tryFoldUnary(HirExpr.Unary u) {
        HirExpr op = HirRewriter.unwrapTransparent(u.operand());
        if (op instanceof HirExpr.Throw) {
            // A throwing operand makes the operation throw (BIP032).
            return op;
        }
        if (!(op instanceof HirExpr.Const c)) {
            return null;
        }
        if (u.op() == HirExpr.UnaryOp.NOT) {
            return new HirExpr.Const(
                    !Truth.test(c.value()),
                    u.meta().withKind(PrimitiveKind.BOOL).withWideningRank(-1));
        }
        if (!(c.value() instanceof Number n)) {
            return null;
        }
        PrimitiveKind rk = u.meta().kind();
        if (u.op() == HirExpr.UnaryOp.BIT_NOT) {
            Object inverted =
                    switch (rk) {
                        case INT -> ~n.intValue();
                        case LONG -> ~n.longValue();
                        default -> null;
                    };
            return inverted != null ? applyWidening(inverted, rk, u.meta()) : null;
        }
        Object negated =
                switch (rk) {
                    case INT -> -n.intValue();
                    case LONG -> -n.longValue();
                    case FLOAT16 ->
                            org.babblelang.runtime.jvm.Float16.fromBits(
                                    org.babblelang.runtime.jvm.Float16.negBits(
                                            ((org.babblelang.runtime.jvm.Float16) n).rawBits()));
                    case BFLOAT16 ->
                            org.babblelang.runtime.jvm.BFloat16.fromBits(
                                    org.babblelang.runtime.jvm.BFloat16.negBits(
                                            ((org.babblelang.runtime.jvm.BFloat16) n).rawBits()));
                    case FLOAT -> -n.floatValue();
                    case DOUBLE -> -n.doubleValue();
                    default -> null;
                };
        return negated != null ? applyWidening(negated, rk, u.meta()) : null;
    }

    static HirExpr tryFoldBinary(HirExpr.Binary b, HirModule module) {
        HirExpr enumFolded = HirEnumOpt.tryFoldEnumBinary(b, module);
        if (enumFolded != null) {
            return enumFolded;
        }
        HirExpr l = HirRewriter.unwrapTransparent(b.left());
        HirExpr r = HirRewriter.unwrapTransparent(b.right());
        // A throwing operand makes the operation throw, after the left operand (BIP032): HirDce
        // then sees a def of it as a jump, as HirLiveness does.
        if (l instanceof HirExpr.Throw) {
            return l;
        }
        if (r instanceof HirExpr.Throw) {
            return HirEffectAnalysis.isPureNothrowTerminating(b.left(), module)
                    ? r
                    : new HirExpr.Block(
                            List.of(b.left(), r), false, new String[0], List.of(), -1, r.meta());
        }
        // Zero-divisor throw folding: a mod 0 / a // 0 -> (eval a if impure; throw
        // ArithmeticException("/ by zero"))
        if ((b.op() == HirExpr.BinaryOp.MOD || b.op() == HirExpr.BinaryOp.FLOOR_DIV)
                && (b.meta().kind() == PrimitiveKind.INT || b.meta().kind() == PrimitiveKind.LONG)
                && HirEffectAnalysis.isNumericKind(b.left().meta().kind())
                && HirEffectAnalysis.isNumericKind(b.right().meta().kind())
                && r instanceof HirExpr.Const rc0
                && rc0.value() instanceof Number rn0
                && rn0.longValue() == 0L) {
            ExprMeta throwMeta = b.meta().withKind(PrimitiveKind.NONE).withWideningRank(-1);
            ExprMeta strMeta =
                    new ExprMeta(
                                    b.meta().line(),
                                    PrimitiveKind.NONE,
                                    -1,
                                    null,
                                    b.meta().effects(),
                                    true,
                                    true)
                            .withSpanAndInlineSite(b.meta().span(), b.meta().inlineSite());
            HirExpr msg = new HirExpr.Const("/ by zero", strMeta);
            HirExpr ctorCall =
                    HirExpr.Call.javaConstructor(
                            null,
                            "java.lang.ArithmeticException",
                            true,
                            ARITH_EXN_CTOR,
                            List.of(msg),
                            throwMeta);
            HirExpr throwExpr = new HirExpr.Throw(ctorCall, true, throwMeta);
            if (HirEffectAnalysis.isPureNothrowTerminating(b.left(), module)) {
                return throwExpr;
            }
            return new HirExpr.Block(
                    List.of(b.left(), throwExpr),
                    false,
                    new String[0],
                    List.of(),
                    -1,
                    b.meta().withKind(PrimitiveKind.NONE).withWideningRank(-1));
        }
        if (!(l instanceof HirExpr.Const lc)
                || !(r instanceof HirExpr.Const rc)
                || b.meta().checkedType() != null) {
            return null;
        }
        if (b.op().isComparison() && HirEffectAnalysis.canLowerComparison(b)) {
            PrimitiveKind lk = b.left().meta().kind();
            PrimitiveKind rk = b.right().meta().kind();
            int cmp;
            if (lk == PrimitiveKind.BOOL
                    && rk == PrimitiveKind.BOOL
                    && lc.value() instanceof Boolean lb
                    && rc.value() instanceof Boolean rb) {
                boolean eq = lb.booleanValue() == rb.booleanValue();
                boolean res = b.op() == HirExpr.BinaryOp.EQ ? eq : !eq;
                return new HirExpr.Const(
                        res, b.meta().withKind(PrimitiveKind.BOOL).withWideningRank(-1));
            } else if (lk == PrimitiveKind.CHAR
                    && rk == PrimitiveKind.CHAR
                    && lc.value() instanceof Character lch
                    && rc.value() instanceof Character rch) {
                cmp = Character.compare(lch, rch);
            } else if (lc.value() instanceof Number ln && rc.value() instanceof Number rn) {
                PrimitiveKind common = PrimitiveKind.comparisonKind(lk, rk);
                boolean res;
                if (common == PrimitiveKind.FLOAT) {
                    float lf = ln.floatValue();
                    float rf = rn.floatValue();
                    res =
                            switch (b.op()) {
                                case LT -> lf < rf;
                                case LTE -> lf <= rf;
                                case EQ -> lf == rf;
                                case NEQ -> lf != rf;
                                case GTE -> lf >= rf;
                                case GT -> lf > rf;
                                default -> throw new IllegalStateException();
                            };
                } else if (common == PrimitiveKind.DOUBLE) {
                    double ld = ln.doubleValue();
                    double rd = rn.doubleValue();
                    res =
                            switch (b.op()) {
                                case LT -> ld < rd;
                                case LTE -> ld <= rd;
                                case EQ -> ld == rd;
                                case NEQ -> ld != rd;
                                case GTE -> ld >= rd;
                                case GT -> ld > rd;
                                default -> throw new IllegalStateException();
                            };
                } else {
                    cmp =
                            switch (common) {
                                case BYTE, SHORT, INT ->
                                        Integer.compare(ln.intValue(), rn.intValue());
                                case LONG -> Long.compare(ln.longValue(), rn.longValue());
                                default -> throw new IllegalStateException();
                            };
                    res =
                            switch (b.op()) {
                                case LT -> cmp < 0;
                                case LTE -> cmp <= 0;
                                case EQ -> cmp == 0;
                                case NEQ -> cmp != 0;
                                case GTE -> cmp >= 0;
                                case GT -> cmp > 0;
                                default -> throw new IllegalStateException();
                            };
                }
                return new HirExpr.Const(
                        res, b.meta().withKind(PrimitiveKind.BOOL).withWideningRank(-1));
            } else {
                return null;
            }
            boolean res =
                    switch (b.op()) {
                        case LT -> cmp < 0;
                        case LTE -> cmp <= 0;
                        case EQ -> cmp == 0;
                        case NEQ -> cmp != 0;
                        case GTE -> cmp >= 0;
                        case GT -> cmp > 0;
                        default -> throw new IllegalStateException();
                    };
            return new HirExpr.Const(
                    res, b.meta().withKind(PrimitiveKind.BOOL).withWideningRank(-1));
        }

        if (b.op() == HirExpr.BinaryOp.ADD
                && b.left().meta().stringType()
                && b.right().meta().stringType()
                && lc.value() instanceof String ls
                && rc.value() instanceof String rs) {
            if (ls.length() + rs.length() <= ENodeConstFolder.MAX_FOLDED_STRING_LENGTH) {
                return new HirExpr.Const(
                        ls + rs,
                        new ExprMeta(
                                b.meta().line(),
                                PrimitiveKind.NONE,
                                -1,
                                null,
                                b.meta().effects(),
                                true,
                                true));
            }
            return null;
        }

        PrimitiveKind rk = b.meta().kind();
        if (rk == PrimitiveKind.BOOL
                && b.op().isBitwise()
                && !b.op().isShift()
                && lc.value() instanceof Boolean lb
                && rc.value() instanceof Boolean rb) {
            boolean res =
                    switch (b.op()) {
                        case BIT_AND -> lb.booleanValue() & rb.booleanValue();
                        case BIT_OR -> lb.booleanValue() | rb.booleanValue();
                        case BIT_XOR -> lb.booleanValue() ^ rb.booleanValue();
                        default -> throw new IllegalStateException();
                    };
            return new HirExpr.Const(
                    res, b.meta().withKind(PrimitiveKind.BOOL).withWideningRank(-1));
        }
        if (!rk.isPrimitive()
                || !(lc.value() instanceof Number ln)
                || !(rc.value() instanceof Number rn)
                || !HirEffectAnalysis.isNumericKind(b.left().meta().kind())
                || !HirEffectAnalysis.isNumericKind(b.right().meta().kind())) {
            return null;
        }
        Object result =
                switch (rk) {
                    case INT ->
                            switch (b.op()) {
                                case ADD -> ln.intValue() + rn.intValue();
                                case SUB -> ln.intValue() - rn.intValue();
                                case MUL -> ln.intValue() * rn.intValue();
                                case FLOOR_DIV ->
                                        rn.intValue() != 0
                                                ? Math.floorDiv(ln.intValue(), rn.intValue())
                                                : null;
                                case MOD ->
                                        rn.intValue() != 0
                                                ? Math.floorMod(ln.intValue(), rn.intValue())
                                                : null;
                                case BIT_AND -> ln.intValue() & rn.intValue();
                                case BIT_OR -> ln.intValue() | rn.intValue();
                                case BIT_XOR -> ln.intValue() ^ rn.intValue();
                                case SHL -> ln.intValue() << rn.intValue();
                                case SHR -> ln.intValue() >> rn.intValue();
                                case USHR -> ln.intValue() >>> rn.intValue();
                                default -> null;
                            };
                    case LONG ->
                            switch (b.op()) {
                                case ADD -> ln.longValue() + rn.longValue();
                                case SUB -> ln.longValue() - rn.longValue();
                                case MUL -> ln.longValue() * rn.longValue();
                                case FLOOR_DIV ->
                                        rn.longValue() != 0L
                                                ? Math.floorDiv(ln.longValue(), rn.longValue())
                                                : null;
                                case MOD ->
                                        rn.longValue() != 0L
                                                ? Math.floorMod(ln.longValue(), rn.longValue())
                                                : null;
                                case BIT_AND -> ln.longValue() & rn.longValue();
                                case BIT_OR -> ln.longValue() | rn.longValue();
                                case BIT_XOR -> ln.longValue() ^ rn.longValue();
                                case SHL -> ln.longValue() << rn.intValue();
                                case SHR -> ln.longValue() >> rn.intValue();
                                case USHR -> ln.longValue() >>> rn.intValue();
                                default -> null;
                            };
                    case FLOAT16 -> {
                        short a =
                                ln instanceof org.babblelang.runtime.jvm.Float16 f
                                        ? f.rawBits()
                                        : org.babblelang.runtime.jvm.Float16.fromFloatBits(
                                                ln.floatValue());
                        short bb =
                                rn instanceof org.babblelang.runtime.jvm.Float16 f
                                        ? f.rawBits()
                                        : org.babblelang.runtime.jvm.Float16.fromFloatBits(
                                                rn.floatValue());
                        yield switch (b.op()) {
                            case ADD ->
                                    org.babblelang.runtime.jvm.Float16.fromBits(
                                            org.babblelang.runtime.jvm.Float16.addBits(a, bb));
                            case SUB ->
                                    org.babblelang.runtime.jvm.Float16.fromBits(
                                            org.babblelang.runtime.jvm.Float16.subBits(a, bb));
                            case MUL ->
                                    org.babblelang.runtime.jvm.Float16.fromBits(
                                            org.babblelang.runtime.jvm.Float16.mulBits(a, bb));
                            case DIV ->
                                    org.babblelang.runtime.jvm.Float16.fromBits(
                                            org.babblelang.runtime.jvm.Float16.divBits(a, bb));
                            default -> null;
                        };
                    }
                    case BFLOAT16 -> {
                        short a =
                                ln instanceof org.babblelang.runtime.jvm.BFloat16 bf
                                        ? bf.rawBits()
                                        : org.babblelang.runtime.jvm.BFloat16.fromFloatBits(
                                                ln.floatValue());
                        short bb =
                                rn instanceof org.babblelang.runtime.jvm.BFloat16 bf
                                        ? bf.rawBits()
                                        : org.babblelang.runtime.jvm.BFloat16.fromFloatBits(
                                                rn.floatValue());
                        yield switch (b.op()) {
                            case ADD ->
                                    org.babblelang.runtime.jvm.BFloat16.fromBits(
                                            org.babblelang.runtime.jvm.BFloat16.addBits(a, bb));
                            case SUB ->
                                    org.babblelang.runtime.jvm.BFloat16.fromBits(
                                            org.babblelang.runtime.jvm.BFloat16.subBits(a, bb));
                            case MUL ->
                                    org.babblelang.runtime.jvm.BFloat16.fromBits(
                                            org.babblelang.runtime.jvm.BFloat16.mulBits(a, bb));
                            case DIV ->
                                    org.babblelang.runtime.jvm.BFloat16.fromBits(
                                            org.babblelang.runtime.jvm.BFloat16.divBits(a, bb));
                            default -> null;
                        };
                    }
                    case FLOAT ->
                            switch (b.op()) {
                                case ADD -> ln.floatValue() + rn.floatValue();
                                case SUB -> ln.floatValue() - rn.floatValue();
                                case MUL -> ln.floatValue() * rn.floatValue();
                                case DIV -> ln.floatValue() / rn.floatValue();
                                default -> null;
                            };
                    case DOUBLE ->
                            switch (b.op()) {
                                case ADD -> ln.doubleValue() + rn.doubleValue();
                                case SUB -> ln.doubleValue() - rn.doubleValue();
                                case MUL -> ln.doubleValue() * rn.doubleValue();
                                case DIV -> ln.doubleValue() / rn.doubleValue();
                                default -> null;
                            };
                    default -> null;
                };
        return result != null ? applyWidening(result, rk, b.meta()) : null;
    }

    static HirExpr tryFoldLogic(HirExpr.Logic l) {
        HirExpr left = HirRewriter.unwrapTransparent(l.left());
        if (!(left instanceof HirExpr.Const lc)) {
            return null;
        }
        boolean lv = Truth.test(lc.value());
        if (l.op() == HirExpr.LogicOp.AND) {
            if (!lv) {
                return new HirExpr.Const(
                        false, l.meta().withKind(PrimitiveKind.BOOL).withWideningRank(-1));
            }
            return (l.right().meta().kind() == PrimitiveKind.BOOL && l.meta().wideningRank() < 0)
                    ? l.right()
                    : null;
        }
        if (lv) {
            return new HirExpr.Const(
                    true, l.meta().withKind(PrimitiveKind.BOOL).withWideningRank(-1));
        }
        return (l.right().meta().kind() == PrimitiveKind.BOOL && l.meta().wideningRank() < 0)
                ? l.right()
                : null;
    }

    static HirExpr.Const coerceConstForVar(HirExpr.Const c, HirVar var, int defWideningRank) {
        PrimitiveKind vk = var.primitiveKind();
        Object val = c.value();
        PrimitiveKind ck = c.meta().kind();
        if (defWideningRank >= 0) {
            HirExpr.Const widened =
                    applyWidening(val, ck, c.meta().withWideningRank(defWideningRank));
            if (widened == null) return null;
            val = widened.value();
            ck = widened.meta().kind();
        }
        if (vk.isPrimitive()) {
            return convertConstToKind(val, ck, vk, c.meta().withWideningRank(-1));
        }
        if (val == null || val instanceof String) {
            return new HirExpr.Const(
                    val, c.meta().withKind(PrimitiveKind.NONE).withWideningRank(-1));
        }
        return null;
    }

    static HirExpr.Const applyWidening(Object value, PrimitiveKind currentKind, ExprMeta meta) {
        int rank = meta.wideningRank();
        if (rank < 0) {
            return new HirExpr.Const(value, meta.withKind(currentKind).withWideningRank(-1));
        }
        if (!(value instanceof Number n) || rank >= WIDENING_KINDS.length) {
            return null;
        }
        PrimitiveKind target = WIDENING_KINDS[rank];
        return new HirExpr.Const(
                convertNumber(n, target), meta.withKind(target).withWideningRank(-1));
    }

    static HirExpr.Const convertConstToKind(
            Object val, PrimitiveKind from, PrimitiveKind to, ExprMeta meta) {
        if (from == to) {
            return applyWidening(val, to, meta);
        }
        if (to == PrimitiveKind.NONE && (val == null || val instanceof String)) {
            return new HirExpr.Const(val, meta.withKind(PrimitiveKind.NONE).withWideningRank(-1));
        }
        if (val instanceof Number n && HirEffectAnalysis.isNumericKind(to)) {
            return applyWidening(convertNumber(n, to), to, meta);
        }
        return null;
    }

    static Number convertNumber(Number n, PrimitiveKind to) {
        return switch (to) {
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
            default -> n.doubleValue();
        };
    }

    /** Prunes an {@link HirExpr.If} whose condition is a constant. */
    static HirExpr tryPruneIf(HirExpr.If i) {
        if (!(i.cond() instanceof HirExpr.Const condConst)) {
            return null;
        }
        return adaptIfBranch(
                Truth.test(condConst.value()) ? i.thenBranch() : i.elseBranch(), i.meta());
    }

    /** Adapts a chosen {@code If} branch to {@code ifMeta}, or returns {@code null} if unsafe. */
    static HirExpr adaptIfBranch(HirExpr chosen, ExprMeta ifMeta) {
        if (chosen == null) {
            if (ifMeta.kind() == PrimitiveKind.NONE && ifMeta.wideningRank() < 0) {
                return new HirExpr.Const(null, ifMeta);
            }
            return null;
        }
        HirExpr unwrapped = HirRewriter.unwrapTransparent(chosen);
        if (unwrapped instanceof HirExpr.Const c
                && chosen instanceof HirExpr.Block blk
                && !blk.opensNamespaceScope()
                && blk.declaredVars().isEmpty()
                && blk.innerWideningRank() < 0) {
            HirExpr.Const converted =
                    convertConstToKind(c.value(), c.meta().kind(), ifMeta.kind(), ifMeta);
            if (converted != null) {
                return converted;
            }
        }
        if (chosen.meta().kind() == ifMeta.kind()
                && chosen.meta().wideningRank() < 0
                && ifMeta.wideningRank() < 0) {
            return chosen;
        }
        if (chosen.meta().kind() == ifMeta.kind()
                && ifMeta.wideningRank() >= 0
                && chosen instanceof HirExpr.Block b
                && b.innerWideningRank() < 0
                && b.meta().wideningRank() < 0) {
            return new HirExpr.Block(
                    b.statements(),
                    b.opensNamespaceScope(),
                    b.declaredNames(),
                    b.declaredVars(),
                    -1,
                    b.meta().withWideningRank(ifMeta.wideningRank()));
        }
        return null;
    }

    enum ConstMatch {
        YES,
        NO,
        UNKNOWN
    }

    /** Folds or trims a {@link HirExpr.Match} whose scrutinee is a known constant {@code sc}. */
    static HirExpr tryFoldConstMatch(HirExpr.Const sc, HirExpr.Match m, HirModule module) {
        List<HirExpr.MatchArm> arms = m.arms();
        int firstSurviving = 0;
        for (int i = 0; i < arms.size(); i++) {
            HirExpr.MatchArm arm = arms.get(i);
            ConstMatch res = matchConstPattern(arm.pattern(), sc.value());
            if (res == ConstMatch.NO) {
                if (HirEffectAnalysis.isPatternPureNothrowTerminating(arm.pattern(), module)) {
                    firstSurviving = i + 1;
                    continue;
                }
                break;
            }
            if (res == ConstMatch.YES
                    && arm.guard() == null
                    && HirEffectAnalysis.isPatternPureNothrowTerminating(arm.pattern(), module)) {
                if (arm.boundVars().isEmpty()) {
                    return adaptMatchArmBody(arm.body(), arm.bodyWideningRank(), m.meta());
                }
                if (arm.pattern() instanceof HirPattern.Bind bp
                        && bp.inner() == null
                        && !bp.var().isCaptured()
                        && arm.boundVars().size() == 1
                        && bp.var().primitiveKind() == sc.meta().kind()) {
                    HirExpr.Const boundConst = coerceConstForVar(sc, bp.var(), -1);
                    if (boundConst != null) {
                        HirExpr.Def def =
                                new HirExpr.Def(
                                        bp.var().name(),
                                        new LoweringTargets.DefTarget(
                                                LoweringTargets.DefKind.LEXICAL, -1),
                                        bp.var(),
                                        boundConst,
                                        boundConst.meta());
                        return new HirExpr.Block(
                                List.of(def, arm.body()),
                                false,
                                new String[0],
                                arm.boundVars(),
                                arm.bodyWideningRank(),
                                m.meta());
                    }
                }
                break;
            }
            break;
        }
        if (firstSurviving == arms.size() && m.elseArm() != null) {
            HirExpr.MatchElse ea = m.elseArm();
            if (ea.var() == null) {
                return adaptMatchArmBody(ea.body(), ea.bodyWideningRank(), m.meta());
            }
            if (!ea.var().isCaptured() && ea.var().primitiveKind() == sc.meta().kind()) {
                HirExpr.Const boundConst = coerceConstForVar(sc, ea.var(), -1);
                if (boundConst != null) {
                    HirExpr.Def def =
                            new HirExpr.Def(
                                    ea.var().name(),
                                    new LoweringTargets.DefTarget(
                                            LoweringTargets.DefKind.LEXICAL, -1),
                                    ea.var(),
                                    boundConst,
                                    boundConst.meta());
                    return new HirExpr.Block(
                            List.of(def, ea.body()),
                            false,
                            new String[0],
                            List.of(ea.var()),
                            ea.bodyWideningRank(),
                            m.meta());
                }
            }
        }
        if (firstSurviving > 0) {
            return new HirExpr.Match(
                    m.scrutinee(),
                    m.scrutineeVar(),
                    new ArrayList<>(arms.subList(firstSurviving, arms.size())),
                    m.elseArm(),
                    m.exhaustive(),
                    m.meta());
        }
        return null;
    }

    static HirExpr adaptMatchArmBody(HirExpr body, int bodyWideningRank, ExprMeta matchMeta) {
        HirExpr unwrapped = HirRewriter.unwrapTransparent(body);
        if (unwrapped instanceof HirExpr.Const c && bodyWideningRank < 0) {
            HirExpr.Const converted =
                    convertConstToKind(c.value(), c.meta().kind(), matchMeta.kind(), matchMeta);
            if (converted != null) {
                return converted;
            }
        }
        if (bodyWideningRank < 0
                && body.meta().kind() == matchMeta.kind()
                && body.meta().wideningRank() < 0
                && matchMeta.wideningRank() < 0) {
            return body;
        }
        return new HirExpr.Block(
                List.of(body), false, new String[0], List.of(), bodyWideningRank, matchMeta);
    }

    static ConstMatch matchConstPattern(HirPattern pat, Object scrutVal) {
        return switch (pat) {
            case HirPattern.Wildcard ignored -> ConstMatch.YES;
            case HirPattern.Const pc -> {
                if (pc.isEnum()) {
                    yield ConstMatch.UNKNOWN;
                }
                yield constPatternEquals(scrutVal, pc.value()) ? ConstMatch.YES : ConstMatch.NO;
            }
            case HirPattern.BabbleEnumConst ignored -> ConstMatch.NO;
            case HirPattern.Bind b ->
                    b.inner() == null ? ConstMatch.YES : matchConstPattern(b.inner(), scrutVal);
            case HirPattern.Or o -> {
                boolean anyUnknown = false;
                for (HirPattern alt : o.alternatives()) {
                    ConstMatch r = matchConstPattern(alt, scrutVal);
                    if (r == ConstMatch.YES) {
                        yield anyUnknown ? ConstMatch.UNKNOWN : ConstMatch.YES;
                    }
                    if (r == ConstMatch.UNKNOWN) {
                        anyUnknown = true;
                    }
                }
                yield anyUnknown ? ConstMatch.UNKNOWN : ConstMatch.NO;
            }
            case HirPattern.Relational rel -> {
                HirExpr rhsU = HirRewriter.unwrapTransparent(rel.rhs());
                if (!(rhsU instanceof HirExpr.Const rc)) {
                    yield ConstMatch.UNKNOWN;
                }
                if (rel.op() == HirExpr.BinaryOp.EQ) {
                    yield constPatternEquals(scrutVal, rc.value()) ? ConstMatch.YES : ConstMatch.NO;
                }
                if (rel.op() == HirExpr.BinaryOp.NEQ) {
                    yield constPatternEquals(scrutVal, rc.value()) ? ConstMatch.NO : ConstMatch.YES;
                }
                if (scrutVal == null || rc.value() == null) {
                    yield ConstMatch.NO;
                }
                Integer cmp = compareConstScalars(scrutVal, rc.value());
                if (cmp == null) {
                    yield ConstMatch.UNKNOWN;
                }
                boolean ok =
                        switch (rel.op()) {
                            case LT -> cmp < 0;
                            case LTE -> cmp <= 0;
                            case GT -> cmp > 0;
                            case GTE -> cmp >= 0;
                            default -> false;
                        };
                yield ok ? ConstMatch.YES : ConstMatch.NO;
            }
            case HirPattern.RangeTest rt -> {
                if (scrutVal == null) {
                    yield ConstMatch.NO;
                }
                HirExpr loU = HirRewriter.unwrapTransparent(rt.lo());
                HirExpr hiU = HirRewriter.unwrapTransparent(rt.hi());
                if (!(loU instanceof HirExpr.Const loC) || !(hiU instanceof HirExpr.Const hiC)) {
                    yield ConstMatch.UNKNOWN;
                }
                long step = 1L;
                if (rt.step() != null) {
                    HirExpr stU = HirRewriter.unwrapTransparent(rt.step());
                    if (!(stU instanceof HirExpr.Const stC)
                            || !(stC.value() instanceof Number sn)
                            || sn.longValue() <= 0L) {
                        yield ConstMatch.UNKNOWN;
                    }
                    step = sn.longValue();
                }
                if (scrutVal instanceof Number vn
                        && loC.value() instanceof Number ln
                        && hiC.value() instanceof Number hn
                        && (isFloatOrDouble(vn) || isFloatOrDouble(ln) || isFloatOrDouble(hn))) {
                    double v = vn.doubleValue();
                    double l = ln.doubleValue();
                    double h = hn.doubleValue();
                    yield (v >= l && (rt.inclusive() ? v <= h : v < h))
                            ? ConstMatch.YES
                            : ConstMatch.NO;
                }
                Integer cLo = compareConstScalars(scrutVal, loC.value());
                Integer cHi = compareConstScalars(scrutVal, hiC.value());
                if (cLo == null || cHi == null) {
                    yield ConstMatch.UNKNOWN;
                }
                boolean inBounds = cLo >= 0 && (rt.inclusive() ? cHi <= 0 : cHi < 0);
                if (!inBounds) {
                    yield ConstMatch.NO;
                }
                if (step == 1L) {
                    yield ConstMatch.YES;
                }
                if (scrutVal instanceof Number vn && loC.value() instanceof Number ln) {
                    yield (Long.remainderUnsigned(vn.longValue() - ln.longValue(), step) == 0L)
                            ? ConstMatch.YES
                            : ConstMatch.NO;
                }
                if (scrutVal instanceof Character vc && loC.value() instanceof Character lc) {
                    yield (((long) vc - (long) lc) % step == 0L) ? ConstMatch.YES : ConstMatch.NO;
                }
                yield ConstMatch.UNKNOWN;
            }
            default -> ConstMatch.UNKNOWN;
        };
    }

    private static boolean isFloatOrDouble(Object v) {
        return v instanceof Double || v instanceof Float;
    }
}
