package org.babblelang.opt.hir;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import org.babblelang.analysis.BuiltinAxioms;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.egraph.ENodeConstFolder;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirPattern;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.HirPurity;
import org.babblelang.opt.HirRewriter;
import org.babblelang.runtime.jvm.Truth;

/**
 * Shared deterministic constant folding, zero-divisor throw folding, range deforestation, and
 * scalar constant coercion helpers for HIR optimization passes ({@link HirEGraphSimplifyPass} and
 * future {@code -O2} SCCP/AEGraph passes; {@code BIP039-I0}).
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
            case Float ignored -> PrimitiveKind.FLOAT;
            case Double ignored -> PrimitiveKind.DOUBLE;
            case Character ignored -> PrimitiveKind.CHAR;
            case null, default -> PrimitiveKind.NONE;
        };
    }

    static HirExpr.Const tryFoldModuleExportGet(HirExpr.ModuleExportGet g, HirModule module) {
        LoweringTargets.ModuleExportTarget target = g.target();
        Object val = target.constantValue();
        if (val == null
                || !target.definitelyInitialized()
                || g.meta().checkedType() != null
                || !HirPurity.isPureNothrowTerminating(g.receiver(), module)) {
            return null;
        }
        PrimitiveKind kind = primitiveKindOf(val);
        if (!kind.isPrimitive() || g.meta().kind() != kind) {
            return null;
        }
        return applyWidening(val, kind, g.meta());
    }

    static HirExpr.Const tryFoldLocalNameRead(
            HirExpr.NameRead nr, java.util.Map<String, Object> localConstDefs) {
        if (localConstDefs.isEmpty()
                || !nr.finalBinding()
                || !nr.definitelyDefined()
                || nr.meta().checkedType() != null) {
            return null;
        }
        Object val = localConstDefs.get(nr.name());
        if (val == null) {
            return null;
        }
        if (val instanceof String) {
            if (nr.meta().kind() != PrimitiveKind.NONE || nr.meta().wideningRank() >= 0) {
                return null;
            }
            ExprMeta strMeta =
                    new ExprMeta(
                            nr.meta().span(),
                            nr.meta().inlineSite(),
                            PrimitiveKind.NONE,
                            -1,
                            null,
                            org.babblelang.analysis.model.EffectSet.EMPTY,
                            true,
                            true,
                            true,
                            false,
                            null,
                            true,
                            true,
                            false);
            return new HirExpr.Const(val, strMeta);
        }
        PrimitiveKind kind = primitiveKindOf(val);
        if (!kind.isPrimitive() || nr.meta().kind() != kind) {
            return null;
        }
        return applyWidening(
                val, kind, nr.meta().withEffects(org.babblelang.analysis.model.EffectSet.EMPTY));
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
            return HirPurity.isPureNothrowTerminating(b.left(), module)
                    ? r
                    : new HirExpr.Block(
                            List.of(b.left(), r), false, new String[0], List.of(), -1, r.meta());
        }
        // Zero-divisor throw folding: a mod 0 / a // 0 -> (eval a if impure; throw
        // ArithmeticException("/ by zero"))
        if ((b.op() == HirExpr.BinaryOp.MOD || b.op() == HirExpr.BinaryOp.FLOOR_DIV)
                && (b.meta().kind() == PrimitiveKind.INT || b.meta().kind() == PrimitiveKind.LONG)
                && HirPurity.isNumericKind(b.left().meta().kind())
                && HirPurity.isNumericKind(b.right().meta().kind())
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
                    new HirExpr.JavaConstructorCall(
                            null,
                            "java.lang.ArithmeticException",
                            true,
                            ARITH_EXN_CTOR,
                            List.of(msg),
                            throwMeta);
            HirExpr throwExpr = new HirExpr.Throw(ctorCall, true, throwMeta);
            if (HirPurity.isPureNothrowTerminating(b.left(), module)) {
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
        if (b.op().isComparison() && HirPurity.canLowerComparison(b)) {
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
                || !HirPurity.isNumericKind(b.left().meta().kind())
                || !HirPurity.isNumericKind(b.right().meta().kind())) {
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

    static HirExpr tryFoldJavaCall(HirExpr.JavaMethodCall c, HirModule module) {
        HirExpr rangeFolded = tryFoldRangeCall(c, module);
        if (rangeFolded != null) {
            return rangeFolded;
        }
        Method m = c.target().method();
        if (c.target().isStatic()
                && c.pureStaticReceiver()
                && BuiltinAxioms.current().isFoldable(m)) {
            if (c.meta().checkedType() != null) {
                return null;
            }
            Class<?>[] pts = m.getParameterTypes();
            if (pts.length != c.args().size()) {
                return null;
            }
            Object[] jArgs = new Object[pts.length];
            for (int i = 0; i < pts.length; i++) {
                HirExpr arg = HirRewriter.unwrapTransparent(c.args().get(i));
                if (!(arg instanceof HirExpr.Const ac) || !(ac.value() instanceof Number n)) {
                    return null;
                }
                if (pts[i] == double.class) jArgs[i] = n.doubleValue();
                else if (pts[i] == float.class) jArgs[i] = n.floatValue();
                else if (pts[i] == int.class) jArgs[i] = n.intValue();
                else if (pts[i] == long.class) jArgs[i] = n.longValue();
                else return null;
            }
            try {
                Object res = m.invoke(null, jArgs);
                PrimitiveKind rk = PrimitiveKind.ofJavaClass(m.getReturnType());
                if (rk != PrimitiveKind.NONE && res != null) {
                    return applyWidening(res, rk, c.meta());
                }
            } catch (Exception ignored) {
                return null;
            }
        }
        if (!c.target().isStatic()
                && BuiltinAxioms.current().isFoldable(m)
                && HirPurity.isStringCheckedType(c.meta().checkedType())
                && c.args().isEmpty()) {
            HirExpr recv = HirRewriter.unwrapTransparent(c.receiver());
            if (!(recv instanceof HirExpr.Const rc) || !(rc.value() instanceof String s)) {
                return null;
            }
            try {
                Object res = m.invoke(s);
                if (res instanceof Integer iVal) {
                    return applyWidening(iVal, PrimitiveKind.INT, c.meta());
                }
                if (res instanceof Boolean bVal) {
                    return new HirExpr.Const(
                            bVal, c.meta().withKind(PrimitiveKind.BOOL).withWideningRank(-1));
                }
                if (res instanceof String sVal) {
                    return new HirExpr.Const(
                            sVal,
                            new ExprMeta(
                                    c.meta().line(),
                                    PrimitiveKind.NONE,
                                    -1,
                                    null,
                                    c.meta().effects(),
                                    true,
                                    true));
                }
            } catch (Exception ignored) {
                return null;
            }
        }
        return null;
    }

    /**
     * Deforests {@code .contains*}, {@code .start*}, {@code .end*}, {@code .inclusive}, and {@code
     * .isEmpty} on inline {@link HirExpr.Range} expressions (including {@code .step(constPos)} and
     * {@code .reversed()}).
     */
    private static HirExpr tryFoldRangeCall(HirExpr.JavaMethodCall c, HirModule module) {
        if (c.target().isStatic()
                || c.meta().checkedType() != null
                || c.meta().wideningRank() >= 0) {
            return null;
        }
        Class<?> owner = c.target().method().getDeclaringClass();
        org.babblelang.analysis.CoreRuntimeTypes.Kind ownerKind =
                org.babblelang.analysis.CoreRuntimeTypes.ofClass(owner);
        if (ownerKind == null
                || !ownerKind.isRange()
                || ownerKind == org.babblelang.analysis.CoreRuntimeTypes.Kind.COMPARABLE_RANGE) {
            return null;
        }
        // Unwrap .reversed() and at most one .step(constPos) to reach the underlying HirExpr.Range.
        long stepVal = 1L;
        boolean sawStep = false;
        HirExpr cur = HirRewriter.unwrapTransparent(c.receiver());
        while (cur instanceof HirExpr.JavaMethodCall inner && !inner.target().isStatic()) {
            String iname = inner.target().method().getName();
            if ("reversed".equals(iname) && inner.args().isEmpty()) {
                cur = HirRewriter.unwrapTransparent(inner.receiver());
                continue;
            }
            if ("step".equals(iname) && inner.args().size() == 1 && !sawStep) {
                HirExpr sArg = HirRewriter.unwrapTransparent(inner.args().get(0));
                if (!(sArg instanceof HirExpr.Const sc)
                        || !(sc.value() instanceof Number sn)
                        || sn.longValue() <= 0L) {
                    return null;
                }
                stepVal = sn.longValue();
                sawStep = true;
                cur = HirRewriter.unwrapTransparent(inner.receiver());
                continue;
            }
            break;
        }
        if (!(cur instanceof HirExpr.Range rng)) {
            return null;
        }
        PrimitiveKind ek = rng.elemKind();
        if (!ek.isPrimitive()) {
            return null;
        }
        HirExpr lo = HirRewriter.unwrapTransparent(rng.start());
        HirExpr hi = HirRewriter.unwrapTransparent(rng.end());
        if (!HirPurity.isPureNothrowTerminating(lo, module)
                || !HirPurity.isPureNothrowTerminating(hi, module)) {
            return null;
        }
        String name = c.target().method().getName();
        int ln = c.meta().line();
        ExprMeta boolMeta = ExprMeta.of(ln, PrimitiveKind.BOOL);
        if (c.args().isEmpty()) {
            if ("inclusive".equals(name)) {
                return new HirExpr.Const(rng.inclusive(), boolMeta);
            }
            if (("startInt".equals(name)
                            || "startLong".equals(name)
                            || "startChar".equals(name)
                            || "startDouble".equals(name))
                    && lo.meta().kind() == c.meta().kind()
                    && lo.meta().wideningRank() < 0) {
                return lo;
            }
            if (("endInt".equals(name)
                            || "endLong".equals(name)
                            || "endChar".equals(name)
                            || "endDouble".equals(name))
                    && hi.meta().kind() == c.meta().kind()
                    && hi.meta().wideningRank() < 0) {
                return hi;
            }
            if ("isEmpty".equals(name)
                    && lo instanceof HirExpr.Const lc
                    && hi instanceof HirExpr.Const hc) {
                boolean empty =
                        switch (ek) {
                            case BYTE, SHORT, INT ->
                                    rng.inclusive()
                                            ? ((Number) lc.value()).intValue()
                                                    > ((Number) hc.value()).intValue()
                                            : ((Number) lc.value()).intValue()
                                                    >= ((Number) hc.value()).intValue();
                            case LONG ->
                                    rng.inclusive()
                                            ? ((Number) lc.value()).longValue()
                                                    > ((Number) hc.value()).longValue()
                                            : ((Number) lc.value()).longValue()
                                                    >= ((Number) hc.value()).longValue();
                            case CHAR ->
                                    rng.inclusive()
                                            ? (Character) lc.value() > (Character) hc.value()
                                            : (Character) lc.value() >= (Character) hc.value();
                            case FLOAT16, BFLOAT16, FLOAT, DOUBLE -> {
                                double a = ((Number) lc.value()).doubleValue();
                                double b = ((Number) hc.value()).doubleValue();
                                yield rng.inclusive() ? !(a <= b) : !(a < b);
                            }
                            default -> false;
                        };
                return new HirExpr.Const(empty, boolMeta);
            }
            return null;
        }
        if (c.args().size() == 1
                && ("containsInt".equals(name)
                        || "containsLong".equals(name)
                        || "containsChar".equals(name))) {
            HirExpr x = HirRewriter.unwrapTransparent(c.args().get(0));
            if (x.meta().kind() != ek
                    || x.meta().wideningRank() >= 0
                    || lo.meta().kind() != ek
                    || lo.meta().wideningRank() >= 0
                    || hi.meta().kind() != ek
                    || hi.meta().wideningRank() >= 0) {
                return null;
            }
            // Only duplicate x/lo if cheap pure leaf (Const or VarRead) so no expression is
            // duplicated!
            if (!isCheapPureLeaf(x, module)
                    || !isCheapPureLeaf(lo, module)
                    || !isCheapPureLeaf(hi, module)) {
                return null;
            }
            HirExpr loCheck = new HirExpr.Binary(HirExpr.BinaryOp.LTE, lo, x, "", "", boolMeta);
            HirExpr hiCheck =
                    new HirExpr.Binary(
                            rng.inclusive() ? HirExpr.BinaryOp.LTE : HirExpr.BinaryOp.LT,
                            x,
                            hi,
                            "",
                            "",
                            boolMeta);
            HirExpr boundsCheck =
                    new HirExpr.Logic(HirExpr.LogicOp.AND, loCheck, hiCheck, boolMeta);
            if (stepVal == 1L) {
                return boundsCheck;
            }
            // Stepped contains deforestation: lo <= x and x < hi and (x - lo) mod step == 0 (when x
            // - lo cannot overflow)
            if (ek == PrimitiveKind.INT
                    && lo instanceof HirExpr.Const lc
                    && hi instanceof HirExpr.Const hc
                    && lc.value() instanceof Number lNum
                    && hc.value() instanceof Number hNum) {
                long span = (long) hNum.intValue() - (long) lNum.intValue();
                if (span >= 0L && span <= Integer.MAX_VALUE) {
                    ExprMeta intMeta = ExprMeta.of(ln, PrimitiveKind.INT);
                    HirExpr diff = new HirExpr.Binary(HirExpr.BinaryOp.SUB, x, lo, "", "", intMeta);
                    HirExpr stepC = new HirExpr.Const((int) stepVal, intMeta);
                    HirExpr rem =
                            new HirExpr.Binary(HirExpr.BinaryOp.MOD, diff, stepC, "", "", intMeta);
                    HirExpr zero = new HirExpr.Const(0, intMeta);
                    HirExpr stepCheck =
                            new HirExpr.Binary(HirExpr.BinaryOp.EQ, rem, zero, "", "", boolMeta);
                    return new HirExpr.Logic(HirExpr.LogicOp.AND, boundsCheck, stepCheck, boolMeta);
                }
            }
            if (ek == PrimitiveKind.LONG
                    && lo instanceof HirExpr.Const lc
                    && hi instanceof HirExpr.Const hc
                    && lc.value() instanceof Number lNum
                    && hc.value() instanceof Number hNum
                    && lNum.longValue() >= 0L
                    && hNum.longValue() >= lNum.longValue()) {
                ExprMeta longMeta = ExprMeta.of(ln, PrimitiveKind.LONG);
                HirExpr diff = new HirExpr.Binary(HirExpr.BinaryOp.SUB, x, lo, "", "", longMeta);
                HirExpr stepC = new HirExpr.Const(stepVal, longMeta);
                HirExpr rem =
                        new HirExpr.Binary(HirExpr.BinaryOp.MOD, diff, stepC, "", "", longMeta);
                HirExpr zero = new HirExpr.Const(0L, longMeta);
                HirExpr stepCheck =
                        new HirExpr.Binary(HirExpr.BinaryOp.EQ, rem, zero, "", "", boolMeta);
                return new HirExpr.Logic(HirExpr.LogicOp.AND, boundsCheck, stepCheck, boolMeta);
            }
        }
        return null;
    }

    private static boolean isCheapPureLeaf(HirExpr expr, HirModule module) {
        if (expr instanceof HirExpr.Const) {
            return true;
        }
        return expr instanceof HirExpr.VarRead v && HirPurity.isPureNothrowTerminating(v, module);
    }

    private static HirExpr unwrapBounds(HirExpr expr) {
        HirExpr cur = HirRewriter.unwrapTransparent(expr);
        while (cur instanceof HirExpr.Narrow n && n.narrowKind() == HirExpr.NarrowKind.BOUNDS) {
            cur = HirRewriter.unwrapTransparent(n.operand());
        }
        return cur;
    }

    static boolean samePureScalarLeaf(HirExpr a, HirExpr b, HirModule module) {
        HirExpr ua = unwrapBounds(a);
        HirExpr ub = unwrapBounds(b);
        if (ua instanceof HirExpr.Const ca && ub instanceof HirExpr.Const cb) {
            return java.util.Objects.equals(ca.value(), cb.value())
                    && ca.meta().kind() == cb.meta().kind();
        }
        return ua instanceof HirExpr.VarRead va
                && ub instanceof HirExpr.VarRead vb
                && va.var().id() == vb.var().id()
                && HirPurity.isPureNothrowTerminating(va, module);
    }

    static Long asIntegral(HirExpr expr) {
        if (expr instanceof HirExpr.Const c && c.value() instanceof Number n) {
            if (c.meta().kind() == PrimitiveKind.INT) return (long) n.intValue();
            if (c.meta().kind() == PrimitiveKind.LONG) return n.longValue();
        }
        return null;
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
        if (val instanceof Number n && HirPurity.isNumericKind(to)) {
            return applyWidening(convertNumber(n, to), to, meta);
        }
        return null;
    }

    private static Number convertNumber(Number n, PrimitiveKind to) {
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

    /** Folds explicit {@link HirExpr.Widen} on constants and lossless widening chains. */
    static HirExpr tryFoldWiden(HirExpr.Widen w) {
        HirExpr op = HirRewriter.unwrapTransparent(w.operand());
        int rank = w.wideningRank();
        if (op instanceof HirExpr.Const c && c.value() instanceof Number) {
            return applyWidening(c.value(), c.meta().kind(), w.meta().withWideningRank(rank));
        }
        PrimitiveKind target = PrimitiveKind.ofNumericRank(rank);
        if (target != PrimitiveKind.NONE
                && op.meta().kind() == target
                && hasExactPrimitiveStack(op)) {
            return op;
        }
        if (op instanceof HirExpr.Widen inner && inner.operand().meta().kind().isPrimitive()) {
            int r1 = inner.wideningRank();
            if (r1 == rank || (r1 <= 3 && rank <= 3 && r1 < rank) || (r1 <= 2 && rank == 5)) {
                return new HirExpr.Widen(
                        inner.operand(), Math.max(r1, rank), w.meta().withWideningRank(-1));
            }
        }
        return null;
    }

    /**
     * Folds explicit {@link HirExpr.Convert} on constants, identity, bounds, and box/unbox chains.
     */
    static HirExpr tryFoldConvert(HirExpr.Convert cv) {
        if (cv.meta().wideningRank() >= 0 || cv.meta().checkedType() != null) {
            return null;
        }
        if (cv.isChecked()) {
            return tryFoldCheckedConvert(cv);
        }
        HirExpr op = HirRewriter.unwrapTransparent(cv.operand());
        PrimitiveKind to = cv.targetKind();
        PrimitiveKind from = op.meta().kind();
        if (from == to && hasExactPrimitiveStack(op)) {
            return op;
        }
        if (op instanceof HirExpr.Const c) {
            Object folded = tryEvalProvenConstConvert(c.value(), to);
            if (folded != null) {
                return new HirExpr.Const(folded, cv.meta().withKind(to).withWideningRank(-1));
            }
        }
        // unbox[T](box(a)) -> a when a already has exact stack kind T
        if (op instanceof HirExpr.Convert inner
                && !inner.isChecked()
                && inner.targetKind() == PrimitiveKind.NONE
                && to.isPrimitive()
                && inner.operand().meta().kind() == to
                && hasExactPrimitiveStack(inner.operand())) {
            return inner.operand();
        }
        return null;
    }

    private static HirExpr tryFoldCheckedConvert(HirExpr.Convert cv) {
        HirExpr op = HirRewriter.unwrapTransparent(cv.operand());
        if (op.meta().wideningRank() >= 0 || op.meta().checkedType() != null) {
            return null;
        }
        PrimitiveKind to = cv.targetKind();
        PrimitiveKind from = op.meta().kind();
        if (op instanceof HirExpr.Const c) {
            Object foldedVal = tryEvalCheckedConstConvert(c.value(), to);
            if (foldedVal != null) {
                return new HirExpr.Const(
                        foldedVal,
                        cv.meta().withKind(to).withEffects(EffectSet.EMPTY).withWideningRank(-1));
            }
            return null;
        }
        if (IntBounds.isDiscreteIntegral(from) && IntBounds.isDiscreteIntegral(to)) {
            IntBounds ob = localIntBounds(op, 0);
            if (ob != null
                    && ob.min() >= IntBounds.minValue(to)
                    && ob.max() <= IntBounds.maxValue(to)) {
                HirExpr.ProvenConvert pv =
                        new HirExpr.ProvenConvert(
                                cv.operand(),
                                to,
                                cv.meta()
                                        .withKind(to)
                                        .withEffects(EffectSet.EMPTY)
                                        .withWideningRank(-1));
                HirExpr simplified = tryFoldProvenConvert(pv);
                return simplified != null ? simplified : pv;
            }
        }
        return null;
    }

    private static Object tryEvalCheckedConstConvert(Object val, PrimitiveKind to) {
        if (!IntBounds.isDiscreteIntegral(to)) {
            return null;
        }
        if (val instanceof Float || val instanceof Double) {
            if (to == PrimitiveKind.CHAR) {
                return null;
            }
            double d = ((Number) val).doubleValue();
            if (Double.isNaN(d)) {
                return null;
            }
            if (to == PrimitiveKind.LONG) {
                return (!Double.isInfinite(d) && d >= -0x1p63 && d < 0x1p63) ? (long) d : null;
            }
            double minExclusive = IntBounds.minValue(to) - 1.0;
            double maxExclusive = IntBounds.maxValue(to) + 1.0;
            return (d > minExclusive && d < maxExclusive) ? boxIntegral((long) d, to) : null;
        }
        if (val instanceof Number || val instanceof Character) {
            long l = val instanceof Character c ? c.charValue() : ((Number) val).longValue();
            return (l >= IntBounds.minValue(to) && l <= IntBounds.maxValue(to))
                    ? boxIntegral(l, to)
                    : null;
        }
        return null;
    }

    private static Object boxIntegral(long l, PrimitiveKind to) {
        return switch (to) {
            case BYTE -> (byte) l;
            case SHORT -> (short) l;
            case INT -> (int) l;
            case LONG -> l;
            case CHAR -> (char) l;
            default -> null;
        };
    }

    private static Object tryEvalProvenConstConvert(Object val, PrimitiveKind to) {
        if (val instanceof Number n) {
            if (HirPurity.isNumericKind(to)) {
                return convertNumber(n, to);
            }
            if (to == PrimitiveKind.CHAR) {
                return (char) n.intValue();
            }
        } else if (val instanceof Character ch) {
            if (HirPurity.isNumericKind(to)) {
                return convertNumber((int) ch.charValue(), to);
            }
            if (to == PrimitiveKind.CHAR) {
                return ch;
            }
        } else if (val instanceof Boolean b && to == PrimitiveKind.BOOL) {
            return b;
        }
        return null;
    }

    /**
     * Folds {@link HirExpr.ProvenConvert} on constants, identity, sign-extension shift pairs
     * ({@code ((x << 24) >> 24) -> byte}), and lossless widening prefixes ({@code BIP064-I2}).
     */
    static HirExpr tryFoldProvenConvert(HirExpr.ProvenConvert pv) {
        if (pv.meta().wideningRank() >= 0 || pv.meta().checkedType() != null) {
            return null;
        }
        HirExpr op = HirRewriter.unwrapTransparent(pv.operand());
        if (op.meta().wideningRank() >= 0 || op.meta().checkedType() != null) {
            return null;
        }
        PrimitiveKind to = pv.targetKind();
        PrimitiveKind from = op.meta().kind();
        if (from == to && hasExactPrimitiveStack(op)) {
            return op;
        }
        if (op instanceof HirExpr.Const c) {
            Object folded = tryEvalProvenConstConvert(c.value(), to);
            if (folded != null) {
                return new HirExpr.Const(folded, pv.meta().withKind(to).withWideningRank(-1));
            }
        }
        // Sign-extension shift-pair elision: ProvenConvert[byte]((x << 24) >> 24) ->
        // ProvenConvert[byte](x),
        // ProvenConvert[int]((v << 32) >> 32) -> ProvenConvert[int](v), etc.
        if ((to == PrimitiveKind.BYTE || to == PrimitiveKind.SHORT || to == PrimitiveKind.INT)
                && (from == PrimitiveKind.INT || from == PrimitiveKind.LONG)
                && op instanceof HirExpr.Binary shr
                && shr.op() == HirExpr.BinaryOp.SHR) {
            int srcBits = from == PrimitiveKind.LONG ? 64 : 32;
            int dstBits = to == PrimitiveKind.BYTE ? 8 : (to == PrimitiveKind.SHORT ? 16 : 32);
            int needed = srcBits - dstBits;
            if (needed > 0 && constShiftCount(shr.right(), srcBits) == needed) {
                HirExpr innerLeft = HirRewriter.unwrapTransparent(shr.left());
                if (innerLeft instanceof HirExpr.Binary shl
                        && shl.op() == HirExpr.BinaryOp.SHL
                        && shl.meta().kind() == from
                        && shl.meta().wideningRank() < 0
                        && shl.meta().checkedType() == null
                        && constShiftCount(shl.right(), srcBits) == needed) {
                    HirExpr raw = shl.left();
                    if (raw.meta().kind() == from
                            && raw.meta().wideningRank() < 0
                            && raw.meta().checkedType() == null) {
                        return new HirExpr.ProvenConvert(raw, to, pv.meta().withWideningRank(-1));
                    }
                }
            }
        }
        // Lossless intermediate integral widening: ProvenConvert[to](ProvenConvert[k1](x: k0))
        if (op instanceof HirExpr.ProvenConvert inner
                && inner.meta().wideningRank() < 0
                && inner.meta().checkedType() == null) {
            PrimitiveKind k0 = inner.operand().meta().kind();
            PrimitiveKind k1 = inner.targetKind();
            boolean losslessIntegral =
                    (k0 == PrimitiveKind.BYTE
                                    && (k1 == PrimitiveKind.SHORT
                                            || k1 == PrimitiveKind.INT
                                            || k1 == PrimitiveKind.LONG))
                            || ((k0 == PrimitiveKind.SHORT || k0 == PrimitiveKind.CHAR)
                                    && (k1 == PrimitiveKind.INT || k1 == PrimitiveKind.LONG))
                            || (k0 == PrimitiveKind.INT && k1 == PrimitiveKind.LONG);
            if (losslessIntegral) {
                if (k0 == to && hasExactPrimitiveStack(inner.operand())) {
                    return inner.operand();
                }
                return new HirExpr.ProvenConvert(
                        inner.operand(), to, pv.meta().withWideningRank(-1));
            }
        }
        return null;
    }

    private static int constShiftCount(HirExpr expr, int width) {
        HirExpr u = HirRewriter.unwrapTransparent(expr);
        if (u instanceof HirExpr.Const c && c.value() instanceof Number n) {
            return width == 64 ? (int) (n.longValue() & 63L) : (n.intValue() & 31);
        }
        return -1;
    }

    static IntBounds localIntBounds(HirExpr expr, int depth) {
        if (expr == null) {
            return null;
        }
        HirExpr u = HirRewriter.unwrapTransparent(expr);
        PrimitiveKind kind = u.meta().kind();
        if (!IntBounds.isDiscreteIntegral(kind)) {
            return null;
        }
        if (u.meta().bounds() != null) {
            return u.meta().bounds();
        }
        if (depth > 8) {
            return IntBounds.full(kind);
        }
        if (u instanceof HirExpr.Const c) {
            if (c.value() instanceof Number n) {
                return IntBounds.exact(n.longValue());
            }
            if (c.value() instanceof Character ch) {
                return IntBounds.exact(ch.charValue());
            }
        }
        if (u instanceof HirExpr.ProvenConvert pv && pv.meta().wideningRank() < 0) {
            PrimitiveKind sk = pv.operand().meta().kind();
            if (IntBounds.isDiscreteIntegral(sk)) {
                IntBounds ob = localIntBounds(pv.operand(), depth + 1);
                if (ob != null) {
                    return IntBounds.convert(ob, sk, kind);
                }
            }
        }
        if (u instanceof HirExpr.Convert cv && cv.meta().wideningRank() < 0) {
            if (cv.isChecked()) {
                return IntBounds.full(kind);
            }
            PrimitiveKind sk = cv.operand().meta().kind();
            if (IntBounds.isDiscreteIntegral(sk)) {
                IntBounds ob = localIntBounds(cv.operand(), depth + 1);
                if (ob != null) {
                    return IntBounds.convert(ob, sk, kind);
                }
            }
        }
        if (u instanceof HirExpr.Widen w && w.meta().wideningRank() < 0) {
            PrimitiveKind sk = w.operand().meta().kind();
            if (IntBounds.isDiscreteIntegral(sk)) {
                IntBounds ob = localIntBounds(w.operand(), depth + 1);
                if (ob != null) {
                    return IntBounds.convert(ob, sk, kind);
                }
            }
        }
        if (u instanceof HirExpr.Binary b
                && b.meta().checkedType() == null
                && b.meta().wideningRank() < 0
                && (kind == PrimitiveKind.INT || kind == PrimitiveKind.LONG)
                && b.left().meta().kind() == kind
                && IntBounds.isDiscreteIntegral(b.right().meta().kind())) {
            IntBounds lb = localIntBounds(b.left(), depth + 1);
            IntBounds rb = localIntBounds(b.right(), depth + 1);
            if (lb != null && rb != null) {
                IntBounds res =
                        switch (b.op()) {
                            case BIT_AND -> IntBounds.bitAnd(lb, rb, kind);
                            case BIT_OR -> IntBounds.bitOr(lb, rb, kind);
                            case BIT_XOR -> IntBounds.bitXor(lb, rb, kind);
                            case SHL -> IntBounds.shl(lb, rb, kind);
                            case SHR -> IntBounds.shr(lb, rb, kind);
                            case USHR -> IntBounds.ushr(lb, rb, kind);
                            case ADD -> IntBounds.add(lb, rb, kind);
                            case SUB -> IntBounds.sub(lb, rb, kind);
                            case MOD -> IntBounds.floorMod(lb, rb, kind);
                            default -> IntBounds.full(kind);
                        };
                if (res != null) {
                    return res;
                }
            }
        }
        return IntBounds.full(kind);
    }

    private static boolean hasExactPrimitiveStack(HirExpr expr) {
        return expr instanceof HirExpr.Const
                || expr instanceof HirExpr.VarRead
                || expr instanceof HirExpr.Binary
                || expr instanceof HirExpr.Unary
                || expr instanceof HirExpr.Convert
                || expr instanceof HirExpr.ProvenConvert
                || expr instanceof HirExpr.Widen
                || expr instanceof HirExpr.If;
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
                if (HirPurity.isPatternPureNothrowTerminating(arm.pattern(), module)) {
                    firstSurviving = i + 1;
                    continue;
                }
                break;
            }
            if (res == ConstMatch.YES
                    && arm.guard() == null
                    && HirPurity.isPatternPureNothrowTerminating(arm.pattern(), module)) {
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

    /**
     * Folds {@code tuple(...).size()} and {@code tuple(...).get(k)} on pure tuple literals ({@code
     * BIP059}).
     */
    static HirExpr tryFoldCoreMethodCall(HirExpr.CoreMethodCall cm, HirModule module) {
        if (!"tuple".equals(cm.coreKind())
                || cm.meta().checkedType() != null
                || cm.meta().wideningRank() >= 0) {
            return null;
        }
        HirExpr recv = HirRewriter.unwrapTransparent(cm.receiver());
        if (!(recv instanceof HirExpr.CoreCollectionCall cc)
                || !"tuple".equals(cc.collectionKind())) {
            return null;
        }
        List<HirCallArg> elems = cc.args();
        for (HirCallArg a : elems) {
            if (a.spread()) {
                return null;
            }
        }
        if ("size".equals(cm.memberName()) && cm.args().isEmpty()) {
            for (HirCallArg a : elems) {
                if (!HirPurity.isPureNothrowTerminating(a.value(), module)) {
                    return null;
                }
            }
            return new HirExpr.Const(elems.size(), cm.meta().withKind(PrimitiveKind.INT));
        }
        if ("get".equals(cm.memberName()) && cm.args().size() == 1) {
            Long idx = asIntegral(HirRewriter.unwrapTransparent(cm.args().get(0)));
            if (idx == null || idx < 0 || idx >= elems.size()) {
                return null;
            }
            int k = idx.intValue();
            for (int i = 0; i < elems.size(); i++) {
                if (i != k && !HirPurity.isPureNothrowTerminating(elems.get(i).value(), module)) {
                    return null;
                }
            }
            HirExpr chosen = elems.get(k).value();
            PrimitiveKind targetKind = cm.meta().kind();
            if (chosen.meta().kind() == targetKind && chosen.meta().wideningRank() < 0) {
                return chosen;
            }
            if (targetKind == PrimitiveKind.NONE || chosen.meta().kind() == PrimitiveKind.NONE) {
                return new HirExpr.Convert(chosen, targetKind, cm.meta());
            }
        }
        return null;
    }
}
