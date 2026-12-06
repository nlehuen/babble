package org.babblelang.opt.hir;

import java.util.List;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirClass;
import org.babblelang.ir.hir.HirEnumInfo;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirPattern;
import org.babblelang.opt.HirPurity;
import org.babblelang.opt.HirRewriter;

/**
 * Target-neutral HIR optimizations for Babble {@code enum}s ({@code BIP056-D13}): constant folding
 * of {@code .name}/{@code .ordinal}/{@code .value}/{@code valueOf}/{@code fromValue}/{@code
 * compareTo}/{@code ==}/{@code !=}/constant {@code match}, universal {@code .value} injectivity
 * ({@code E.fromValue(e.value) -> e}, {@code a.value == b.value -> a == b}), {@link
 * TypeDescriptor.ValueOrder}-gated monotonicity rewrites, and exact {@link IntBounds} derivation.
 */
final class HirEnumOpt {
    private HirEnumOpt() {}

    static HirClass findEnumClass(HirModule module, String typeId) {
        if (module == null || typeId == null) {
            return null;
        }
        for (HirClass cls : module.classes().values()) {
            if (cls.isEnum() && cls.enumInfo() != null && typeId.equals(cls.typeId())) {
                return cls;
            }
        }
        return null;
    }

    static HirExpr tryFoldEnumOp(HirExpr.EnumOp op, HirModule module) {
        if (op.meta().checkedType() != null) {
            return null;
        }
        HirExpr recv = HirRewriter.unwrapTransparent(op.receiver());
        HirExpr arg = op.arg() != null ? HirRewriter.unwrapTransparent(op.arg()) : null;
        switch (op.op()) {
            case ORDINAL -> {
                if (recv instanceof HirExpr.EnumConstRef e && isPureEnumRef(e, module)) {
                    return HirConstFolder.applyWidening(e.ordinal(), PrimitiveKind.INT, op.meta());
                }
            }
            case NAME -> {
                if (recv instanceof HirExpr.EnumConstRef e
                        && isPureEnumRef(e, module)
                        && op.meta().kind() == PrimitiveKind.NONE
                        && op.meta().wideningRank() < 0) {
                    return new HirExpr.Const(e.constantName(), op.meta());
                }
            }
            case VALUE -> {
                if (recv instanceof HirExpr.EnumConstRef e && isPureEnumRef(e, module)) {
                    HirClass cls = findEnumClass(module, op.typeId());
                    if (cls != null
                            && e.ordinal() >= 0
                            && e.ordinal() < cls.enumInfo().constants().size()) {
                        HirEnumInfo.HirEnumConstant ec =
                                cls.enumInfo().constants().get(e.ordinal());
                        if (ec.hasConstValue()) {
                            Object val = ec.hasConstNull() ? null : ec.constScalarValue();
                            if (op.meta().kind().isPrimitive()) {
                                return HirConstFolder.applyWidening(val, op.valueKind(), op.meta());
                            }
                            if (op.meta().wideningRank() < 0) {
                                return new HirExpr.Const(val, op.meta());
                            }
                        }
                    }
                }
            }
            case VALUE_OF -> {
                if (arg instanceof HirExpr.Const sc
                        && HirPurity.isPureNothrowTerminating(op.receiver(), module)
                        && op.meta().kind() == PrimitiveKind.NONE
                        && op.meta().wideningRank() < 0) {
                    HirClass cls = findEnumClass(module, op.typeId());
                    if (cls != null) {
                        if (!(sc.value() instanceof String s)) {
                            return new HirExpr.Const(null, op.meta());
                        }
                        int ord = cls.enumInfo().resolveOrdinal(s);
                        if (ord >= 0) {
                            String cname = cls.enumInfo().constants().get(ord).name();
                            return new HirExpr.EnumConstRef(
                                    null,
                                    cls.id(),
                                    cls.typeId(),
                                    cls.shape().name(),
                                    cname,
                                    ord,
                                    op.meta());
                        }
                        return new HirExpr.Const(null, op.meta());
                    }
                }
            }
            case FROM_VALUE -> {
                // Universal .value injectivity (BIP056-D13): E.fromValue(e.value) -> e
                if (arg instanceof HirExpr.EnumOp inner
                        && inner.op() == HirExpr.EnumOpKind.VALUE
                        && op.typeId().equals(inner.typeId())
                        && inner.meta().checkedType() == null
                        && inner.receiver().meta().kind() == op.meta().kind()
                        && op.meta().kind() == PrimitiveKind.NONE
                        && op.meta().wideningRank() < 0
                        && HirPurity.isPureNothrowTerminating(op.receiver(), module)) {
                    return inner.receiver();
                }
                if (arg instanceof HirExpr.Const vc
                        && HirPurity.isPureNothrowTerminating(op.receiver(), module)
                        && op.meta().kind() == PrimitiveKind.NONE
                        && op.meta().wideningRank() < 0) {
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
                                        op.meta());
                            }
                        }
                        return new HirExpr.Const(null, op.meta());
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
                            a.ordinal() - b.ordinal(), PrimitiveKind.INT, op.meta());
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

        // Constant equality/ordering on two enum constants of the same enum type.
        if (l instanceof HirExpr.EnumConstRef la
                && r instanceof HirExpr.EnumConstRef rb
                && la.typeId().equals(rb.typeId())
                && isPureEnumRef(la, module)
                && isPureEnumRef(rb, module)) {
            int cmp = Integer.compare(la.ordinal(), rb.ordinal());
            Boolean res =
                    switch (op) {
                        case EQ -> cmp == 0;
                        case NEQ -> cmp != 0;
                        case LT -> cmp < 0;
                        case LTE -> cmp <= 0;
                        case GT -> cmp > 0;
                        case GTE -> cmp >= 0;
                        default -> null;
                    };
            if (res != null) {
                return new HirExpr.Const(
                        res, b.meta().withKind(PrimitiveKind.BOOL).withWideningRank(-1));
            }
        }

        // Universal .value injectivity & ValueOrder-gated monotonicity (BIP056-D13):
        if (l instanceof HirExpr.EnumOp lo
                && r instanceof HirExpr.EnumOp ro
                && lo.op() == HirExpr.EnumOpKind.VALUE
                && ro.op() == HirExpr.EnumOpKind.VALUE
                && lo.typeId().equals(ro.typeId())
                && lo.meta().checkedType() == null
                && ro.meta().checkedType() == null) {
            if (op == HirExpr.BinaryOp.EQ || op == HirExpr.BinaryOp.NEQ) {
                return new HirExpr.Binary(
                        op, lo.receiver(), ro.receiver(), b.leftText(), b.rightText(), b.meta());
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
                        ExprMeta ordMetaL = ExprMeta.of(lo.meta().line(), PrimitiveKind.INT);
                        ExprMeta ordMetaR = ExprMeta.of(ro.meta().line(), PrimitiveKind.INT);
                        HirExpr lOrd =
                                new HirExpr.EnumOp(
                                        HirExpr.EnumOpKind.ORDINAL,
                                        lo.receiver(),
                                        null,
                                        lo.typeId(),
                                        lo.enumName(),
                                        PrimitiveKind.INT,
                                        "I",
                                        true,
                                        ordMetaL);
                        HirExpr rOrd =
                                new HirExpr.EnumOp(
                                        HirExpr.EnumOpKind.ORDINAL,
                                        ro.receiver(),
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
                if (HirPurity.isPatternPureNothrowTerminating(arm.pattern(), module)) {
                    firstSurviving = i + 1;
                    continue;
                }
                break;
            }
            if (res == HirConstFolder.ConstMatch.YES
                    && arm.guard() == null
                    && arm.boundVars().isEmpty()
                    && HirPurity.isPatternPureNothrowTerminating(arm.pattern(), module)) {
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
                    new java.util.ArrayList<>(arms.subList(firstSurviving, arms.size())),
                    m.elseArm(),
                    m.exhaustive(),
                    m.meta());
        }
        return null;
    }

    static IntBounds enumOpBounds(HirExpr.EnumOp op, HirModule module) {
        HirClass cls = findEnumClass(module, op.typeId());
        if (cls == null) {
            return null;
        }
        HirEnumInfo info = cls.enumInfo();
        int n = info.constants().size();
        if (n == 0) {
            return null;
        }
        if (op.op() == HirExpr.EnumOpKind.ORDINAL) {
            return IntBounds.of(0L, n - 1L);
        }
        if (op.op() == HirExpr.EnumOpKind.VALUE
                && IntBounds.isDiscreteIntegral(op.valueKind())
                && allConstValues(info)) {
            IntBounds acc = null;
            for (HirEnumInfo.HirEnumConstant ec : info.constants()) {
                if (ec.hasConstNull() || ec.constScalarValue() == null) {
                    return null;
                }
                Object v = ec.constScalarValue();
                long lv = v instanceof Character ch ? ch : ((Number) v).longValue();
                IntBounds single = IntBounds.exact(lv);
                acc = acc == null ? single : IntBounds.join(acc, single);
            }
            return acc;
        }
        return null;
    }

    private static HirConstFolder.ConstMatch matchEnumPattern(
            HirPattern pat, HirExpr.EnumConstRef sc) {
        return switch (pat) {
            case HirPattern.Wildcard ignored -> HirConstFolder.ConstMatch.YES;
            case HirPattern.BabbleEnumConst bec ->
                    bec.typeId().equals(sc.typeId()) && bec.ordinal() == sc.ordinal()
                            ? HirConstFolder.ConstMatch.YES
                            : HirConstFolder.ConstMatch.NO;
            case HirPattern.Const c -> HirConstFolder.ConstMatch.NO;
            case HirPattern.Bind b ->
                    b.inner() == null
                            ? HirConstFolder.ConstMatch.YES
                            : matchEnumPattern(b.inner(), sc);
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
                int step = 1;
                if (rt.step() != null) {
                    HirExpr st = HirRewriter.unwrapTransparent(rt.step());
                    if (!(st instanceof HirExpr.Const stc)
                            || !(stc.value() instanceof Number sn)
                            || sn.intValue() <= 0) {
                        yield HirConstFolder.ConstMatch.UNKNOWN;
                    }
                    step = sn.intValue();
                }
                int o = sc.ordinal();
                boolean in =
                        o >= lc.ordinal()
                                && (rt.inclusive() ? o <= hc.ordinal() : o < hc.ordinal())
                                && (step == 1 || (o - lc.ordinal()) % step == 0);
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
            case GTE -> HirExpr.BinaryOp.LTE;
            default -> op;
        };
    }

    static boolean isPureEnumRef(HirExpr.EnumConstRef e, HirModule module) {
        return e.receiver() == null || HirPurity.isPureNothrowTerminating(e.receiver(), module);
    }

    private static boolean allConstValues(HirEnumInfo info) {
        if (info == null || !info.hasValue()) {
            return false;
        }
        for (HirEnumInfo.HirEnumConstant ec : info.constants()) {
            if (!ec.hasConstValue()) {
                return false;
            }
        }
        return true;
    }
}
