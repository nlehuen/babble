package org.babblelang.ir.hir;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedPattern;

/**
 * Pattern-matching ({@code match}/{@code case}) lowering for {@link HirBuilder} ({@code BIP038},
 * {@code BIP053-I1}).
 */
final class HirMatchLowerer {
    private final HirBuilder builder;

    HirMatchLowerer(HirBuilder builder) {
        this.builder = builder;
    }

    HirExpr lowerMatch(TypedExpr.Match m) {
        HirExpr scrutinee = builder.lowerExpr(m.scrutinee());
        HirVar scrutineeVar = scrutineeVar(scrutinee);
        List<HirExpr.MatchArm> arms = new ArrayList<>(m.arms().size());
        for (TypedExpr.TypedMatchArm arm : m.arms()) {
            HirPattern pattern = lowerPattern(arm.pattern());
            List<HirVar> boundVars = builder.hirVars(arm.boundVars());
            HirExpr guard = arm.guard() != null ? builder.lowerExpr(arm.guard()) : null;
            HirExpr body = builder.lowerBlock(HirBuilder.unwrapBlock(arm.body()));
            int bodyWiden = builder.normalizeWidenRank(HirBuilder.outerWidenRank(arm.body()));
            arms.add(
                    new HirExpr.MatchArm(
                            pattern, boundVars, guard, body, bodyWiden, arm.span().line()));
        }
        HirExpr.MatchElse elseArm = null;
        if (m.elseArm() != null) {
            TypedExpr.TypedMatchElse ec = m.elseArm();
            HirVar elseVar = ec.binding() != null ? builder.hirVar(ec.binding()) : null;
            HirExpr elseBody = builder.lowerBlock(HirBuilder.unwrapBlock(ec.body()));
            int elseWiden = builder.normalizeWidenRank(HirBuilder.outerWidenRank(ec.body()));
            elseArm = new HirExpr.MatchElse(elseVar, elseBody, elseWiden, ec.span().line());
        }
        boolean exhaustive = m.exhaustive() || builder.lowering.isMatchExhaustive(m.nodeId());
        return new HirExpr.Match(
                scrutinee, scrutineeVar, arms, elseArm, exhaustive, builder.metaOf(m));
    }

    /**
     * Lowers {@code x in c} to {@code match x case in c then (true) else (false)} ({@code x not in
     * c} swaps the arms), so every backend reuses its membership-pattern code.
     */
    HirExpr lowerIn(TypedExpr.In in) {
        HirExpr fastFs = FlagSetHirBuilder.tryLowerFastIn(builder, in);
        if (fastFs != null) {
            return fastFs;
        }
        HirExpr value = builder.lowerExpr(in.left());
        HirVar valueVar = scrutineeVar(value);
        LoweringTargets.MembershipTarget mt = builder.lowering.exprMembershipTarget(in.nodeId());
        if (mt == null) {
            mt = in.membershipTarget();
        }
        int line = in.span().line();
        HirPattern pattern =
                new HirPattern.Membership(
                        builder.lowerExpr(in.right()),
                        mt != null ? mt.kind() : LoweringTargets.MembershipKind.DYNAMIC,
                        mt != null ? mt.elemKind() : PrimitiveKind.NONE,
                        line);
        ExprMeta constMeta =
                new ExprMeta(
                        line,
                        PrimitiveKind.BOOL,
                        0,
                        builder.lowering.checkedType(in.nodeId()),
                        EffectSet.EMPTY,
                        true,
                        false);
        boolean negated = in.negated();
        HirExpr.MatchArm arm =
                new HirExpr.MatchArm(
                        pattern, List.of(), null, new HirExpr.Const(!negated, constMeta), 0, line);
        HirExpr.MatchElse elseArm =
                new HirExpr.MatchElse(null, new HirExpr.Const(negated, constMeta), 0, line);
        return new HirExpr.Match(
                value,
                valueVar,
                List.of(arm),
                elseArm,
                false,
                builder.metaOf(in).withKind(PrimitiveKind.BOOL));
    }

    private HirVar scrutineeVar(HirExpr scrutinee) {
        int ownerId =
                builder.currentCallableId > 0
                        ? builder.functionIds.getOrDefault(builder.currentCallableId, 0)
                        : 0;
        return new HirVar(
                builder.nextVarId++,
                "$match",
                VariableKind.DEFINITION,
                ownerId,
                scrutinee.meta().kind(),
                false,
                true,
                false,
                true,
                false,
                false,
                null,
                scrutinee.meta().flagSet());
    }

    private HirPattern lowerPattern(TypedPattern pat) {
        int line = pat.span().line();
        return switch (pat) {
            case TypedPattern.Or or -> {
                List<HirPattern> alts = new ArrayList<>(or.alternatives().size());
                for (TypedPattern alt : or.alternatives()) {
                    alts.add(lowerPattern(alt));
                }
                yield new HirPattern.Or(alts, line);
            }
            case TypedPattern.Value vp -> {
                if (vp.expr() instanceof TypedExpr.VarRef vr && "_".equals(vr.name())) {
                    yield new HirPattern.Wildcard(line);
                }
                LoweringTargets.PatternConst pc = builder.lowering.patternConst(vp.patternId());
                if (pc == null) {
                    pc = vp.patternConst();
                }
                if (pc != null) {
                    if (pc.isBabbleEnum()) {
                        if (vp.expr() instanceof TypedExpr.BabbleEnumConstRef er
                                && er.receiver() != null) {
                            yield new HirPattern.ValueExpr(builder.lowerExpr(vp.expr()), line);
                        }
                        yield new HirPattern.BabbleEnumConst(
                                pc.babbleEnumTypeId(),
                                pc.babbleEnumName(),
                                pc.enumConstantName(),
                                pc.babbleEnumOrdinal(),
                                line);
                    }
                    yield new HirPattern.Const(
                            pc.value(), pc.enumClass(), pc.enumConstantName(), pc.kind(), line);
                }
                yield new HirPattern.ValueExpr(builder.lowerExpr(vp.expr()), line);
            }
            case TypedPattern.Range rp ->
                    new HirPattern.RangeTest(
                            builder.lowerExpr(rp.low()),
                            builder.lowerExpr(rp.high()),
                            rp.step() != null ? builder.lowerExpr(rp.step()) : null,
                            rp.inclusive(),
                            rp.elemKind(),
                            rp.stringElement(),
                            rp.enumTypeId(),
                            line);
            case TypedPattern.Relational rp -> {
                HirExpr.BinaryOp op =
                        switch (rp.op()) {
                            case "<" -> HirExpr.BinaryOp.LT;
                            case "<=" -> HirExpr.BinaryOp.LTE;
                            case ">" -> HirExpr.BinaryOp.GT;
                            case ">=" -> HirExpr.BinaryOp.GTE;
                            case "==" -> HirExpr.BinaryOp.EQ;
                            case "!=" -> HirExpr.BinaryOp.NEQ;
                            default ->
                                    throw new IllegalStateException(
                                            "Unexpected relational op: " + rp.op());
                        };
                PrimitiveKind sk = builder.lowering.relationalScrutineeKind(rp.patternId());
                if (sk == PrimitiveKind.NONE && rp.scrutineeKind() != null) {
                    sk = rp.scrutineeKind();
                }
                yield new HirPattern.Relational(op, builder.lowerExpr(rp.rhs()), sk, line);
            }
            case TypedPattern.InCollection mp -> {
                LoweringTargets.MembershipTarget mt =
                        builder.lowering.patternMembershipTarget(mp.patternId());
                if (mt == null) {
                    mt = mp.membershipTarget();
                }
                LoweringTargets.MembershipKind kind =
                        mt != null ? mt.kind() : LoweringTargets.MembershipKind.DYNAMIC;
                PrimitiveKind elemKind = mt != null ? mt.elemKind() : PrimitiveKind.NONE;
                yield new HirPattern.Membership(
                        builder.lowerExpr(mp.container()), kind, elemKind, line);
            }
            case TypedPattern.TypeTest tp ->
                    lowerTypeTest(builder.lowering.patternTypeTarget(tp.patternId()), line);
            case TypedPattern.Bind bp -> {
                HirPattern inner =
                        bp.hasExplicitTypeTest()
                                ? lowerTypeTest(
                                        builder.lowering.patternTypeTarget(bp.patternId()), line)
                                : null;
                if (bp.binding() == null) {
                    yield inner != null ? inner : new HirPattern.Wildcard(line);
                }
                yield new HirPattern.Bind(builder.hirVar(bp.binding()), inner, line);
            }
            case TypedPattern.RecordDestructure rd -> {
                HirPattern inner = lowerRecordDestructure(rd, line);
                if (rd.wholeBinding() != null) {
                    yield new HirPattern.Bind(builder.hirVar(rd.wholeBinding()), inner, line);
                }
                yield inner;
            }
            case TypedPattern.SeqDestructure sd -> {
                HirPattern inner = lowerSeqDestructure(sd, line);
                if (sd.wholeBinding() != null) {
                    yield new HirPattern.Bind(builder.hirVar(sd.wholeBinding()), inner, line);
                }
                yield inner;
            }
        };
    }

    private HirPattern.TypeTest lowerTypeTest(LoweringTargets.PatternTypeTarget target, int line) {
        return new HirPattern.TypeTest(
                target != null ? target.builtin() : null,
                target != null ? target.target() : null,
                target != null ? target.intersectionTargets() : List.of(),
                target != null ? target.descriptor() : null,
                line);
    }

    private HirPattern lowerRecordDestructure(TypedPattern.RecordDestructure pat, int line) {
        LoweringTargets.RecordDestructureTarget rd =
                builder.lowering.recordDestructure(pat.patternId());
        if (rd != null) {
            List<HirPattern> subPats = new ArrayList<>(pat.fields().size());
            for (TypedPattern.FieldSubPattern f : pat.fields()) {
                subPats.add(lowerPattern(f.pattern()));
            }
            int classId = -1;
            String jvmName = null;
            if (!rd.isJavaRecord() && rd.babbleTypeId() != null) {
                classId = builder.localClassIdsByShapeId.getOrDefault(rd.babbleTypeId(), -1);
                jvmName =
                        builder.localClassJvmNamesById.getOrDefault(
                                rd.babbleTypeId(), builder.allClassJvmNames.get(rd.babbleTypeId()));
            }
            return new HirPattern.RecordDestructure(
                    lowerTypeTest(rd.typeTest(), line),
                    rd.isJavaRecord(),
                    classId,
                    rd.babbleTypeId(),
                    jvmName,
                    rd.javaRecordClass(),
                    Arrays.asList(rd.fieldNames()),
                    rd.babbleMemberIndices(),
                    Arrays.asList(rd.fieldKinds()),
                    Arrays.asList(rd.javaAccessors()),
                    subPats,
                    line,
                    Arrays.asList(rd.fieldNominalDescriptors()));
        }
        return lowerTypeTest(builder.lowering.patternTypeTarget(pat.patternId()), line);
    }

    private HirPattern lowerSeqDestructure(TypedPattern.SeqDestructure pat, int line) {
        LoweringTargets.SequenceDestructureTarget sd =
                builder.lowering.seqDestructure(pat.patternId());
        if (sd != null) {
            List<HirPattern> elemPats = new ArrayList<>(pat.prefix().size());
            for (TypedPattern ep : pat.prefix()) {
                elemPats.add(lowerPattern(ep));
            }
            HirVar restVar = pat.restBinding() != null ? builder.hirVar(pat.restBinding()) : null;
            HirPattern.TypeTest tt =
                    sd.typeTest() != null ? lowerTypeTest(sd.typeTest(), line) : null;
            List<PrimitiveKind> elemKinds = List.of();
            if (sd.isTuple()
                    && pat.targetType() instanceof org.babblelang.analysis.model.TupleType tup
                    && tup.isConcrete()) {
                List<PrimitiveKind> kinds = new ArrayList<>(tup.size());
                for (org.babblelang.analysis.model.TupleElem el : tup.elements()) {
                    kinds.add(PrimitiveKind.of(el.type()));
                }
                elemKinds = kinds;
            } else if (sd.isTuple() && !pat.elementTypes().isEmpty()) {
                List<PrimitiveKind> kinds = new ArrayList<>(pat.elementTypes().size());
                for (org.babblelang.analysis.model.Type et : pat.elementTypes()) {
                    kinds.add(PrimitiveKind.of(et));
                }
                elemKinds = kinds;
            }
            return new HirPattern.SequenceDestructure(
                    tt,
                    sd.isArray(),
                    sd.isTuple(),
                    sd.arrayClass(),
                    sd.elemKind(),
                    elemKinds,
                    elemPats,
                    sd.hasRest(),
                    restVar,
                    line);
        }
        return lowerTypeTest(builder.lowering.patternTypeTarget(pat.patternId()), line);
    }
}
