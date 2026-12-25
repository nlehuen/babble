package org.babblelang.opt.hir;

import java.util.ArrayList;
import java.util.List;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirClass;
import org.babblelang.ir.hir.HirEnumInfo;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirPattern;
import org.babblelang.opt.HirEffectAnalysis;
import org.babblelang.opt.HirRewriter;

/**
 * Target-neutral HIR optimizations for Babble {@code enum}s ({@code BIP056-D13}): constant folding
 * of {@code .name}/{@code .ordinal}/{@code .value}/{@code valueOf}/{@code fromValue}/{@code
 * compareTo}/{@code ==}/{@code !=}/constant {@code match}, universal {@code .value} injectivity
 * ({@code E.fromValue(e.value) -> e}, {@code a.value == b.value -> a == b}), and {@link
 * TypeDescriptor.ValueOrder}-gated monotonicity rewrites.
 */
final class HirEnumOpt {
    private HirEnumOpt() {}

    static HirClass findEnumClass(HirModule module, String typeId) {
        for (HirClass cls : module.classes().values()) {
            if (cls.isEnum() && typeId.equals(cls.typeId())) {
                return cls;
            }
        }
        return null;
    }

    static HirExpr tryFoldEnumOp(
            HirExpr.Intrinsic in, org.babblelang.ir.hir.HirIntrinsic.EnumOp op, HirModule module) {
        if (in.meta().checkedType() != null) {
            return null;
        }
        HirExpr recv = HirRewriter.unwrapTransparent(in.receiver());
        HirExpr rawArg = op.arg(in.args());
        HirExpr arg = rawArg != null ? HirRewriter.unwrapTransparent(rawArg) : null;
        switch (op.op()) {
            case ORDINAL -> {
                if (recv instanceof HirExpr.EnumConstRef e && isPureEnumRef(e, module)) {
                    return HirConstFolder.applyWidening(e.ordinal(), PrimitiveKind.INT, in.meta());
                }
            }
            case NAME -> {
                if (recv instanceof HirExpr.EnumConstRef e && isPureEnumRef(e, module)) {
                    return new HirExpr.Const(e.constantName(), in.meta());
                }
            }
            case VALUE -> {
                if (recv instanceof HirExpr.EnumConstRef e && isPureEnumRef(e, module)) {
                    HirClass cls = findEnumClass(module, op.typeId());
                    if (cls != null) {
                        HirEnumInfo.HirEnumConstant ec =
                                cls.enumInfo().constants().get(e.ordinal());
                        if (ec.hasConstValue()) {
                            Object val = ec.hasConstNull() ? null : ec.constScalarValue();
                            if (in.meta().kind().isPrimitive()) {
                                return HirConstFolder.applyWidening(val, op.valueKind(), in.meta());
                            }
                            return new HirExpr.Const(val, in.meta());
                        }
                    }
                }
            }
            case VALUE_OF -> {
                if (arg instanceof HirExpr.Const sc
                        && HirEffectAnalysis.isPureNothrowTerminating(in.receiver(), module)) {
                    HirClass cls = findEnumClass(module, op.typeId());
                    if (cls != null) {
                        int ord =
                                sc.value() instanceof String s
                                        ? cls.enumInfo().resolveOrdinal(s)
                                        : -1;
                        if (ord >= 0) {
                            String cname = cls.enumInfo().constants().get(ord).name();
                            return new HirExpr.EnumConstRef(
                                    null,
                                    cls.id(),
                                    cls.typeId(),
                                    cls.shape().name(),
                                    cname,
                                    ord,
                                    in.meta());
                        }
                        return new HirExpr.Const(null, in.meta());
                    }
                }
            }
            case FROM_VALUE -> {
                // Universal .value injectivity (BIP056-D13): E.fromValue(e.value) -> e
                if (arg instanceof HirExpr.Intrinsic innerIn
                        && innerIn.op() instanceof org.babblelang.ir.hir.HirIntrinsic.EnumOp inner
                        && inner.op() == HirExpr.EnumOpKind.VALUE
                        && op.typeId().equals(inner.typeId())
                        && innerIn.meta().checkedType() == null
                        && HirEffectAnalysis.isPureNothrowTerminating(in.receiver(), module)) {
                    return innerIn.receiver();
                }
                if (arg instanceof HirExpr.Const vc
                        && HirEffectAnalysis.isPureNothrowTerminating(in.receiver(), module)) {
                    HirClass cls = findEnumClass(module, op.typeId());
                    if (cls != null && allConstValues(cls.enumInfo())) {
                        for (HirEnumInfo.HirEnumConstant ec : cls.enumInfo().constants()) {
                            Object ev = ec.hasConstNull() ? null : ec.constScalarValue();
                            if (HirConstFolder.constPatternEquals(ev, vc.value())) {
                                return new HirExpr.EnumConstRef(
                                        null,
                                        cls.id(),
                                        cls.typeId(),
                                        cls.shape().name(),
                                        ec.name(),
                                        ec.ordinal(),
                                        in.meta());
                            }
                        }
                        return new HirExpr.Const(null, in.meta());
                    }
                }
            }
            case COMPARE_TO -> {
                if (recv instanceof HirExpr.EnumConstRef a
                        && arg instanceof HirExpr.EnumConstRef b
                        && a.typeId().equals(b.typeId())
                        && isPureEnumRef(a, module)
                        && isPureEnumRef(b, module)) {
                    return HirConstFolder.applyWidening(
                            a.ordinal() - b.ordinal(), PrimitiveKind.INT, in.meta());
                }
            }
            case VALUES -> {}
        }
        return null;
    }

    static HirExpr tryFoldEnumBinary(HirExpr.Binary b, HirModule module) {
        if (b.meta().checkedType() != null || b.meta().wideningRank() >= 0) {
            return null;
        }
        HirExpr.BinaryOp op = b.op();
        HirExpr l = HirRewriter.unwrapTransparent(b.left());
        HirExpr r = HirRewriter.unwrapTransparent(b.right());

        // Constant equality/inequality on two enum constants of the same enum type.
        if ((op == HirExpr.BinaryOp.EQ || op == HirExpr.BinaryOp.NEQ)
                && l instanceof HirExpr.EnumConstRef la
                && r instanceof HirExpr.EnumConstRef rb
                && la.typeId().equals(rb.typeId())
                && isPureEnumRef(la, module)
                && isPureEnumRef(rb, module)) {
            boolean eq = la.ordinal() == rb.ordinal();
            return new HirExpr.Const(
                    op == HirExpr.BinaryOp.EQ ? eq : !eq,
                    b.meta().withKind(PrimitiveKind.BOOL).withWideningRank(-1));
        }

        // Universal .value injectivity & ValueOrder-gated monotonicity (BIP056-D13):
        if (l instanceof HirExpr.Intrinsic lIn
                && lIn.op() instanceof org.babblelang.ir.hir.HirIntrinsic.EnumOp lo
                && r instanceof HirExpr.Intrinsic rIn
                && rIn.op() instanceof org.babblelang.ir.hir.HirIntrinsic.EnumOp ro
                && lo.op() == HirExpr.EnumOpKind.VALUE
                && ro.op() == HirExpr.EnumOpKind.VALUE
                && lo.typeId().equals(ro.typeId())
                && lIn.meta().checkedType() == null
                && rIn.meta().checkedType() == null) {
            if (op == HirExpr.BinaryOp.EQ || op == HirExpr.BinaryOp.NEQ) {
                return new HirExpr.Binary(
                        op, lIn.receiver(), rIn.receiver(), b.leftText(), b.rightText(), b.meta());
            }
            if (op == HirExpr.BinaryOp.LT
                    || op == HirExpr.BinaryOp.LTE
                    || op == HirExpr.BinaryOp.GT
                    || op == HirExpr.BinaryOp.GTE) {
                HirClass cls = findEnumClass(module, lo.typeId());
                if (cls != null) {
                    TypeDescriptor.ValueOrder order = cls.enumInfo().valueOrder();
                    if (order == TypeDescriptor.ValueOrder.STRICTLY_INCREASING
                            || order == TypeDescriptor.ValueOrder.STRICTLY_DECREASING) {
                        HirExpr.BinaryOp ordOp =
                                order == TypeDescriptor.ValueOrder.STRICTLY_DECREASING
                                        ? flipOrderOp(op)
                                        : op;
                        ExprMeta ordMetaL = ExprMeta.of(lIn.meta().line(), PrimitiveKind.INT);
                        ExprMeta ordMetaR = ExprMeta.of(rIn.meta().line(), PrimitiveKind.INT);
                        HirExpr lOrd =
                                HirExpr.Intrinsic.enumOp(
                                        HirExpr.EnumOpKind.ORDINAL,
                                        lIn.receiver(),
                                        null,
                                        lo.typeId(),
                                        lo.enumName(),
                                        PrimitiveKind.INT,
                                        "I",
                                        true,
                                        ordMetaL);
                        HirExpr rOrd =
                                HirExpr.Intrinsic.enumOp(
                                        HirExpr.EnumOpKind.ORDINAL,
                                        rIn.receiver(),
                                        null,
                                        ro.typeId(),
                                        ro.enumName(),
                                        PrimitiveKind.INT,
                                        "I",
                                        true,
                                        ordMetaR);
                        return new HirExpr.Binary(
                                ordOp, lOrd, rOrd, b.leftText(), b.rightText(), b.meta());
                    }
                }
            }
        }
        return null;
    }

    static HirExpr tryFoldEnumMatch(HirExpr.EnumConstRef sc, HirExpr.Match m, HirModule module) {
        if (!isPureEnumRef(sc, module)) {
            return null;
        }
        List<HirExpr.MatchArm> arms = m.arms();
        int firstSurviving = 0;
        for (int i = 0; i < arms.size(); i++) {
            HirExpr.MatchArm arm = arms.get(i);
            HirConstFolder.ConstMatch res = matchEnumPattern(arm.pattern(), sc);
            if (res == HirConstFolder.ConstMatch.NO) {
                if (HirEffectAnalysis.isPatternPureNothrowTerminating(arm.pattern(), module)) {
                    firstSurviving = i + 1;
                    continue;
                }
                break;
            }
            if (res == HirConstFolder.ConstMatch.YES
                    && arm.guard() == null
                    && arm.boundVars().isEmpty()
                    && HirEffectAnalysis.isPatternPureNothrowTerminating(arm.pattern(), module)) {
                return HirConstFolder.adaptMatchArmBody(
                        arm.body(), arm.bodyWideningRank(), m.meta());
            }
            break;
        }
        if (firstSurviving == arms.size()) {
            HirExpr.MatchElse ea = m.elseArm();
            if (ea != null && ea.var() == null) {
                return HirConstFolder.adaptMatchArmBody(ea.body(), ea.bodyWideningRank(), m.meta());
            }
        }
        if (firstSurviving > 0 && firstSurviving < arms.size()) {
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

    private static HirConstFolder.ConstMatch matchEnumPattern(
            HirPattern pat, HirExpr.EnumConstRef sc) {
        return switch (pat) {
            case HirPattern.BabbleEnumConst bec ->
                    bec.typeId().equals(sc.typeId()) && bec.ordinal() == sc.ordinal()
                            ? HirConstFolder.ConstMatch.YES
                            : HirConstFolder.ConstMatch.NO;
            case HirPattern.Const ignored -> HirConstFolder.ConstMatch.NO;
            case HirPattern.Or o -> {
                boolean anyUnknown = false;
                for (HirPattern alt : o.alternatives()) {
                    HirConstFolder.ConstMatch sub = matchEnumPattern(alt, sc);
                    if (sub == HirConstFolder.ConstMatch.YES) {
                        yield anyUnknown
                                ? HirConstFolder.ConstMatch.UNKNOWN
                                : HirConstFolder.ConstMatch.YES;
                    }
                    if (sub == HirConstFolder.ConstMatch.UNKNOWN) {
                        anyUnknown = true;
                    }
                }
                yield anyUnknown ? HirConstFolder.ConstMatch.UNKNOWN : HirConstFolder.ConstMatch.NO;
            }
            case HirPattern.RangeTest rt -> {
                if (!rt.isEnum() || !sc.typeId().equals(rt.enumTypeId())) {
                    yield HirConstFolder.ConstMatch.UNKNOWN;
                }
                HirExpr lo = HirRewriter.unwrapTransparent(rt.lo());
                HirExpr hi = HirRewriter.unwrapTransparent(rt.hi());
                if (!(lo instanceof HirExpr.EnumConstRef lc)
                        || !(hi instanceof HirExpr.EnumConstRef hc)) {
                    yield HirConstFolder.ConstMatch.UNKNOWN;
                }
                long step = 1L;
                if (rt.step() != null) {
                    HirExpr st = HirRewriter.unwrapTransparent(rt.step());
                    if (!(st instanceof HirExpr.Const stc)
                            || !(stc.value() instanceof Number sn)
                            || sn.longValue() <= 0L) {
                        yield HirConstFolder.ConstMatch.UNKNOWN;
                    }
                    step = sn.longValue();
                }
                int o = sc.ordinal();
                boolean in =
                        o >= lc.ordinal()
                                && (rt.inclusive() ? o <= hc.ordinal() : o < hc.ordinal())
                                && (step == 1L || ((long) o - (long) lc.ordinal()) % step == 0L);
                yield in ? HirConstFolder.ConstMatch.YES : HirConstFolder.ConstMatch.NO;
            }
            case HirPattern.Relational rel -> {
                HirExpr rhs = HirRewriter.unwrapTransparent(rel.rhs());
                if (!(rhs instanceof HirExpr.EnumConstRef rc) || !rc.typeId().equals(sc.typeId())) {
                    yield HirConstFolder.ConstMatch.UNKNOWN;
                }
                int cmp = Integer.compare(sc.ordinal(), rc.ordinal());
                boolean ok =
                        switch (rel.op()) {
                            case EQ -> cmp == 0;
                            case NEQ -> cmp != 0;
                            case LT -> cmp < 0;
                            case LTE -> cmp <= 0;
                            case GT -> cmp > 0;
                            case GTE -> cmp >= 0;
                            default -> false;
                        };
                yield ok ? HirConstFolder.ConstMatch.YES : HirConstFolder.ConstMatch.NO;
            }
            default -> HirConstFolder.ConstMatch.UNKNOWN;
        };
    }

    private static HirExpr.BinaryOp flipOrderOp(HirExpr.BinaryOp op) {
        return switch (op) {
            case LT -> HirExpr.BinaryOp.GT;
            case LTE -> HirExpr.BinaryOp.GTE;
            case GT -> HirExpr.BinaryOp.LT;
            default -> HirExpr.BinaryOp.LTE;
        };
    }

    static boolean isPureEnumRef(HirExpr.EnumConstRef e, HirModule module) {
        return e.receiver() == null
                || HirEffectAnalysis.isPureNothrowTerminating(e.receiver(), module);
    }

    static boolean allConstValues(HirEnumInfo info) {
        for (HirEnumInfo.HirEnumConstant ec : info.constants()) {
            if (!ec.hasConstValue()) {
                return false;
            }
        }
        return true;
    }
}
