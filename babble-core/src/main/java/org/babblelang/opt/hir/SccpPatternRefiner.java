package org.babblelang.opt.hir;

import static org.babblelang.opt.HirEffectAnalysis.isPureNothrowTerminating;

import java.util.ArrayList;
import java.util.List;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.IntBounds.CmpOp;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirPattern;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.HirEffectAnalysis;
import org.babblelang.opt.HirRewriter;
import org.babblelang.opt.hir.HirSccpPass.Eval;
import org.babblelang.opt.hir.SccpFlowState.Flow;
import org.babblelang.opt.hir.SccpLattice.Lat;
import org.babblelang.runtime.jvm.Truth;

/**
 * {@code match} pattern reachability classification, per-arm bound narrowing, and dead-arm pruning
 * for {@link HirSccpPass} CVRP ({@code BIP047-D3}, {@code BIP091-D5}).
 */
final class SccpPatternRefiner {
    private SccpPatternRefiner() {}

    enum PatternMatchResult {
        /** Pattern is guaranteed to match every possible value of the scrutinee. */
        ALWAYS,
        /** Pattern is guaranteed NOT to match any possible value of the scrutinee. */
        NEVER,
        /** Pattern may or may not match. */
        MAYBE
    }

    /**
     * Classifies whether {@code pat} always, never, or may match a discrete integral scrutinee with
     * bounds {@code scrutBounds}.
     */
    static PatternMatchResult classifyIntegralPattern(
            HirPattern pat, IntBounds scrutBounds, PrimitiveKind scrutKind, Flow flow) {
        if (scrutBounds == null || !IntBounds.isDiscreteIntegral(scrutKind)) {
            return PatternMatchResult.MAYBE;
        }
        return switch (pat) {
            case HirPattern.Wildcard ignored -> PatternMatchResult.ALWAYS;
            case HirPattern.Bind b ->
                    b.inner() == null
                            ? PatternMatchResult.ALWAYS
                            : classifyIntegralPattern(b.inner(), scrutBounds, scrutKind, flow);
            case HirPattern.Const pc -> {
                if (pc.isEnum() || pc.isNull()) {
                    yield PatternMatchResult.NEVER;
                }
                IntBounds pb = SccpLattice.constToBounds(pc.value(), scrutKind);
                if (pb == null) {
                    yield PatternMatchResult.MAYBE;
                }
                Boolean eq = IntBounds.evalCmp(CmpOp.EQ, scrutBounds, pb);
                if (Boolean.TRUE.equals(eq)) yield PatternMatchResult.ALWAYS;
                if (Boolean.FALSE.equals(eq)) yield PatternMatchResult.NEVER;
                yield PatternMatchResult.MAYBE;
            }
            case HirPattern.Relational rel -> {
                CmpOp cmp = SccpConditionRefiner.toCmpOp(rel.op());
                if (cmp == null || !IntBounds.isDiscreteIntegral(rel.rhs().meta().kind())) {
                    yield PatternMatchResult.MAYBE;
                }
                IntBounds rb = SccpFlowState.exprBounds(rel.rhs(), flow);
                if (rb == null) yield PatternMatchResult.MAYBE;
                Boolean res = IntBounds.evalCmp(cmp, scrutBounds, rb);
                if (Boolean.TRUE.equals(res)) yield PatternMatchResult.ALWAYS;
                if (Boolean.FALSE.equals(res)) yield PatternMatchResult.NEVER;
                yield PatternMatchResult.MAYBE;
            }
            case HirPattern.RangeTest rt -> {
                if (!IntBounds.isDiscreteIntegral(rt.elemKind())) {
                    yield PatternMatchResult.MAYBE;
                }
                IntBounds lo = SccpFlowState.exprBounds(rt.lo(), flow);
                IntBounds hi = SccpFlowState.exprBounds(rt.hi(), flow);
                IntBounds step =
                        rt.step() != null ? SccpFlowState.exprBounds(rt.step(), flow) : null;
                HirRangeBounds rb =
                        HirRangeBounds.of(lo, hi, rt.inclusive(), step, rt.elemKind(), null);
                if (rb == null) yield PatternMatchResult.MAYBE;
                Boolean res = rb.evalContains(scrutBounds);
                if (Boolean.TRUE.equals(res)) yield PatternMatchResult.ALWAYS;
                if (Boolean.FALSE.equals(res)) yield PatternMatchResult.NEVER;
                yield PatternMatchResult.MAYBE;
            }
            case HirPattern.Membership mem -> {
                HirRangeBounds rb = SccpConditionRefiner.rangeBoundsOfExpr(mem.container(), flow);
                if (rb == null) yield PatternMatchResult.MAYBE;
                Boolean res = rb.evalContains(scrutBounds);
                if (Boolean.TRUE.equals(res)) yield PatternMatchResult.ALWAYS;
                if (Boolean.FALSE.equals(res)) yield PatternMatchResult.NEVER;
                yield PatternMatchResult.MAYBE;
            }
            case HirPattern.Or or -> {
                PatternMatchResult orRes = PatternMatchResult.NEVER;
                for (HirPattern alt : or.alternatives()) {
                    PatternMatchResult r =
                            classifyIntegralPattern(alt, scrutBounds, scrutKind, flow);
                    if (r == PatternMatchResult.ALWAYS) {
                        orRes = PatternMatchResult.ALWAYS;
                        break;
                    }
                    if (r == PatternMatchResult.MAYBE) {
                        orRes = PatternMatchResult.MAYBE;
                    }
                }
                if (orRes == PatternMatchResult.MAYBE
                        && refineScrutineeByPattern(or, scrutBounds, scrutKind, false, flow)
                                == null) {
                    orRes = PatternMatchResult.ALWAYS;
                }
                yield orRes;
            }
            default -> PatternMatchResult.MAYBE;
        };
    }

    /**
     * Refines a scrutinee's {@link IntBounds} on either matching ({@code matched == true}) or
     * falling through ({@code matched == false}) an unguarded pattern.
     */
    static IntBounds refineScrutineeByPattern(
            HirPattern pat,
            IntBounds scrutBounds,
            PrimitiveKind scrutKind,
            boolean matched,
            Flow flow) {
        if (scrutBounds == null || !IntBounds.isDiscreteIntegral(scrutKind)) {
            return scrutBounds;
        }
        return switch (pat) {
            case HirPattern.Wildcard ignored -> matched ? scrutBounds : null;
            case HirPattern.Bind b ->
                    b.inner() == null
                            ? (matched ? scrutBounds : null)
                            : refineScrutineeByPattern(
                                    b.inner(), scrutBounds, scrutKind, matched, flow);
            case HirPattern.Const pc -> {
                if (pc.isEnum() || pc.isNull()) {
                    yield matched ? null : scrutBounds;
                }
                IntBounds pb = SccpLattice.constToBounds(pc.value(), scrutKind);
                if (pb == null) yield scrutBounds;
                yield matched ? IntBounds.meet(scrutBounds, pb) : scrutBounds.excluding(pb.min());
            }
            case HirPattern.Relational rel -> {
                CmpOp cmp = SccpConditionRefiner.toCmpOp(rel.op());
                if (cmp == null || !IntBounds.isDiscreteIntegral(rel.rhs().meta().kind())) {
                    yield scrutBounds;
                }
                IntBounds rb = SccpFlowState.exprBounds(rel.rhs(), flow);
                if (rb == null) yield scrutBounds;
                yield IntBounds.refineLeft(cmp, scrutBounds, rb, matched, scrutKind);
            }
            case HirPattern.RangeTest rt -> {
                if (!IntBounds.isDiscreteIntegral(rt.elemKind())) {
                    yield scrutBounds;
                }
                IntBounds lo = SccpFlowState.exprBounds(rt.lo(), flow);
                IntBounds hi = SccpFlowState.exprBounds(rt.hi(), flow);
                IntBounds step =
                        rt.step() != null ? SccpFlowState.exprBounds(rt.step(), flow) : null;
                HirRangeBounds rb =
                        HirRangeBounds.of(lo, hi, rt.inclusive(), step, rt.elemKind(), null);
                yield rb == null ? scrutBounds : rb.refineContains(scrutBounds, matched);
            }
            case HirPattern.Membership mem -> {
                HirRangeBounds rb = SccpConditionRefiner.rangeBoundsOfExpr(mem.container(), flow);
                yield rb == null ? scrutBounds : rb.refineContains(scrutBounds, matched);
            }
            case HirPattern.Or or -> {
                if (!matched) {
                    IntBounds rem = scrutBounds;
                    for (HirPattern alt : or.alternatives()) {
                        rem = refineScrutineeByPattern(alt, rem, scrutKind, false, flow);
                        if (rem == null) {
                            break;
                        }
                    }
                    yield rem;
                }
                IntBounds joined = null;
                for (HirPattern alt : or.alternatives()) {
                    IntBounds altB =
                            refineScrutineeByPattern(alt, scrutBounds, scrutKind, true, flow);
                    if (altB != null) {
                        joined = IntBounds.join(joined, altB);
                    }
                }
                yield joined;
            }
            default -> scrutBounds;
        };
    }

    static Eval evalMatch(HirSccpPass.Runner r, HirExpr.Match m, Flow flow, boolean rewriting) {
        HirModule module = r.module();
        int[] rewrites = r.rewrites();
        Eval scrut = r.eval(m.scrutinee(), flow, rewriting);
        if (!flow.reachable) return new Eval(m, Lat.TOP);
        if (scrut.lat().isConst()
                && m.meta().checkedType() == null
                && scrut.expr() instanceof HirExpr.Const) {
            HirExpr folded =
                    HirConstFolder.tryFoldConstMatch(
                            HirSccpPass.Runner.synthConst(scrut.lat(), m.meta().line()), m, module);
            if (folded != null && !(folded instanceof HirExpr.Match)) {
                Eval armRes = r.eval(folded, flow, rewriting);
                if (rewriting) rewrites[0]++;
                return new Eval(
                        armRes.expr(), SccpLattice.coerceResultLat(armRes.lat(), -1, m.meta()));
            }
        }

        PrimitiveKind scrutKind = m.scrutinee().meta().kind();
        boolean trackIntegral = IntBounds.isDiscreteIntegral(scrutKind);
        IntBounds remaining = trackIntegral ? scrut.lat().boundsFor(scrutKind) : null;
        HirExpr unwrappedScrut = HirRangeBounds.unwrap(scrut.expr());
        HirVar scrutVar =
                (unwrappedScrut instanceof HirExpr.VarRead vr
                                && SccpFlowState.isTrackable(vr.var()))
                        ? vr.var()
                        : null;

        boolean changed = rewriting && scrut.expr() != m.scrutinee();
        List<HirExpr.MatchArm> narms = new ArrayList<>(m.arms().size());
        Flow joined = Flow.unreachable();
        Lat resLat = Lat.TOP;
        boolean exhaustivelyCovered = false;

        for (HirExpr.MatchArm arm : m.arms()) {
            if (exhaustivelyCovered) {
                if (rewriting) {
                    changed = true;
                    rewrites[0]++;
                }
                continue;
            }
            HirPattern np =
                    HirRewriter.rewritePattern(
                            arm.pattern(), child -> r.eval(child, flow.copy(), rewriting).expr());
            PatternMatchResult cls =
                    trackIntegral
                            ? classifyIntegralPattern(np, remaining, scrutKind, flow)
                            : PatternMatchResult.MAYBE;
            if (cls == PatternMatchResult.NEVER
                    && HirEffectAnalysis.isPatternPureNothrowTerminating(np, module)) {
                if (rewriting) {
                    changed = true;
                    rewrites[0]++;
                }
                continue;
            }

            int guardId = r.allocGuardId();
            Flow armFlow = flow.copy();
            for (HirVar bv : arm.boundVars()) armFlow.remove(bv.id());
            IntBounds armScrutBounds =
                    trackIntegral
                            ? refineScrutineeByPattern(np, remaining, scrutKind, true, armFlow)
                            : null;
            if (trackIntegral && armScrutBounds != null) {
                if (scrutVar != null && scrutVar.primitiveKind() == scrutKind) {
                    armFlow.putGuardedBounds(scrutVar.id(), armScrutBounds, scrutKind, guardId);
                }
                if (np instanceof HirPattern.Bind bp
                        && SccpFlowState.isTrackable(bp.var())
                        && bp.var().primitiveKind() == scrutKind) {
                    armFlow.putGuardedBounds(bp.var().id(), armScrutBounds, scrutKind, guardId);
                }
            }

            HirExpr ng = arm.guard();
            if (ng != null) {
                Eval gRes = r.eval(ng, armFlow, rewriting);
                ng = gRes.expr();
                if (gRes.lat().isConst()) {
                    if (Truth.test(gRes.lat().value())) {
                        if (rewriting && isPureNothrowTerminating(ng, module)) {
                            ng = null;
                            changed = true;
                            rewrites[0]++;
                        }
                    } else if (HirEffectAnalysis.isPatternPureNothrowTerminating(np, module)
                            && isPureNothrowTerminating(ng, module)) {
                        if (rewriting) {
                            changed = true;
                            rewrites[0]++;
                        }
                        continue;
                    }
                } else {
                    SccpConditionRefiner.refineByCondition(ng, true, armFlow, guardId);
                }
            }

            Eval bodyRes = r.eval(arm.body(), armFlow, rewriting);
            // If this unguarded arm is the first surviving arm and ALWAYS matches, fold match!
            if (cls == PatternMatchResult.ALWAYS
                    && ng == null
                    && narms.isEmpty()
                    && arm.boundVars().isEmpty()
                    && m.meta().checkedType() == null
                    && isPureNothrowTerminating(scrut.expr(), module)
                    && HirEffectAnalysis.isPatternPureNothrowTerminating(np, module)) {
                flow.copyFrom(armFlow);
                Lat armLat =
                        SccpLattice.coerceResultLat(
                                bodyRes.lat(), arm.bodyWideningRank(), m.meta());
                if (rewriting) {
                    HirExpr adapted =
                            HirConstFolder.adaptMatchArmBody(
                                    bodyRes.expr(), arm.bodyWideningRank(), m.meta());
                    if (adapted != null) {
                        rewrites[0]++;
                        return new Eval(adapted, armLat);
                    }
                }
                return new Eval(m, armLat);
            }

            if (armFlow.reachable) {
                joined = Flow.join(joined, armFlow);
                resLat =
                        Lat.meet(
                                resLat,
                                SccpLattice.coerceResultLat(
                                        bodyRes.lat(), arm.bodyWideningRank(), m.meta()));
            }
            if (rewriting
                    && (np != arm.pattern() || ng != arm.guard() || bodyRes.expr() != arm.body())) {
                changed = true;
                narms.add(
                        new HirExpr.MatchArm(
                                np,
                                arm.boundVars(),
                                ng,
                                bodyRes.expr(),
                                arm.bodyWideningRank(),
                                arm.line()));
            } else {
                narms.add(arm);
            }

            if (ng == null) {
                if (cls == PatternMatchResult.ALWAYS) {
                    exhaustivelyCovered = true;
                } else if (trackIntegral) {
                    remaining = refineScrutineeByPattern(np, remaining, scrutKind, false, flow);
                    if (remaining == null) {
                        exhaustivelyCovered = true;
                    }
                }
            }
        }

        HirExpr.MatchElse ne = m.elseArm();
        if (exhaustivelyCovered) {
            if (ne != null && rewriting) {
                ne = null;
                changed = true;
                rewrites[0]++;
            }
        } else if (ne != null) {
            int guardId = r.allocGuardId();
            Flow elseFlow = flow.copy();
            if (ne.var() != null) elseFlow.remove(ne.var().id());
            if (trackIntegral && remaining != null) {
                if (scrutVar != null && scrutVar.primitiveKind() == scrutKind) {
                    elseFlow.putGuardedBounds(scrutVar.id(), remaining, scrutKind, guardId);
                }
                if (ne.var() != null
                        && SccpFlowState.isTrackable(ne.var())
                        && ne.var().primitiveKind() == scrutKind) {
                    elseFlow.putGuardedBounds(ne.var().id(), remaining, scrutKind, guardId);
                }
            }
            Eval ebRes = r.eval(ne.body(), elseFlow, rewriting);
            // If all arms were pruned and only `else` remains (with no binding), fold directly!
            if (narms.isEmpty()
                    && ne.var() == null
                    && m.meta().checkedType() == null
                    && isPureNothrowTerminating(scrut.expr(), module)) {
                flow.copyFrom(elseFlow);
                Lat eLat =
                        SccpLattice.coerceResultLat(ebRes.lat(), ne.bodyWideningRank(), m.meta());
                if (rewriting) {
                    HirExpr adapted =
                            HirConstFolder.adaptMatchArmBody(
                                    ebRes.expr(), ne.bodyWideningRank(), m.meta());
                    if (adapted != null) {
                        rewrites[0]++;
                        return new Eval(adapted, eLat);
                    }
                }
                return new Eval(m, eLat);
            }
            if (elseFlow.reachable) {
                joined = Flow.join(joined, elseFlow);
                resLat =
                        Lat.meet(
                                resLat,
                                SccpLattice.coerceResultLat(
                                        ebRes.lat(), ne.bodyWideningRank(), m.meta()));
            }
            if (rewriting && ebRes.expr() != ne.body()) {
                changed = true;
                ne =
                        new HirExpr.MatchElse(
                                ne.var(), ebRes.expr(), ne.bodyWideningRank(), ne.line());
            }
        } else if (!m.exhaustive()) {
            joined = Flow.join(joined, flow);
            resLat = Lat.meet(resLat, Lat.ofConst(null, PrimitiveKind.NONE));
        }
        flow.copyFrom(joined);
        if (!rewriting) return new Eval(m, resLat);
        HirExpr.Match rebuilt =
                changed
                        ? new HirExpr.Match(
                                scrut.expr(),
                                m.scrutineeVar(),
                                narms,
                                ne,
                                m.exhaustive() || exhaustivelyCovered,
                                m.meta())
                        : m;
        HirExpr unwrapped = HirRewriter.unwrapTransparent(rebuilt.scrutinee());
        if (unwrapped instanceof HirExpr.Const sc && rebuilt.meta().checkedType() == null) {
            HirExpr folded = HirConstFolder.tryFoldConstMatch(sc, rebuilt, module);
            if (folded != null) {
                rewrites[0]++;
                return new Eval(folded, resLat);
            }
        }
        PrimitiveKind mk = rebuilt.meta().kind();
        HirExpr annotated = SccpFlowState.attachBounds(rebuilt, resLat.boundsFor(mk), mk, true);
        return new Eval(annotated, resLat);
    }
}
