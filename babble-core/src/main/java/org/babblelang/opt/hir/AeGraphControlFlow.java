package org.babblelang.opt.hir;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirPattern;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.ir.hir.IrEffect;
import org.babblelang.opt.HirPurity;
import org.babblelang.opt.HirRewriter;

/**
 * Dominator-scoped structured control-flow lowering, branch-equality propagation ({@code
 * BIP057-D5}), loop/exception write barriers, and {@code literally} opacity for {@link
 * AeGraphBuilder}.
 */
final class AeGraphControlFlow {
    private final AeGraphBuilder b;

    AeGraphControlFlow(AeGraphBuilder builder) {
        this.b = builder;
    }

    AeGraphBuilder.Res visitBlock(HirExpr.Block blk, AeGraphState state) {
        if (blk.isTransparentSingleExpr()) {
            return b.visit(blk.statements().get(0), state);
        }
        state.enterScope();
        List<HirVar> extraVars = new ArrayList<>();
        int[] lastVal = {-1};
        List<HirExpr> ns = b.rewriteStmtList(blk.statements(), state, false, extraVars, lastVal);
        AeGraphState.ScopeFrame blockFrame = state.exitScope();
        state.absorbBranchEffects(blockFrame);

        List<HirVar> allDecl = blk.declaredVars();
        if (!extraVars.isEmpty()) {
            allDecl = new ArrayList<>(blk.declaredVars().size() + extraVars.size());
            allDecl.addAll(blk.declaredVars());
            allDecl.addAll(extraVars);
        }
        HirExpr.Block nb =
                (ns == blk.statements() && allDecl == blk.declaredVars())
                        ? blk
                        : new HirExpr.Block(
                                ns,
                                blk.opensNamespaceScope(),
                                blk.declaredNames(),
                                allDecl,
                                blk.innerWideningRank(),
                                blk.meta());
        if (nb.isTransparentSingleExpr() && nb.statements().get(0) instanceof HirExpr.Const c) {
            b.rewrites[0]++;
            return b.visitConst(c, state);
        }
        boolean prefixPure = true;
        Set<Integer> localIds = null;
        if (!nb.declaredVars().isEmpty()) {
            localIds = new HashSet<>(nb.declaredVars().size());
            for (HirVar dv : nb.declaredVars()) {
                if (!dv.cell()) {
                    localIds.add(dv.id());
                }
            }
        }
        for (int i = 0; i < nb.statements().size() - 1; i++) {
            HirExpr st = nb.statements().get(i);
            if (st instanceof HirExpr.Def d
                    && d.var() != null
                    && localIds != null
                    && localIds.contains(d.var().id())
                    && (d.value() == null || b.fx.effectOf(d.value()).isPureFloatable())) {
                continue;
            }
            if (!b.fx.effectOf(st).isPureFloatable()) {
                prefixPure = false;
                break;
            }
        }
        if (prefixPure
                && lastVal[0] >= 0
                && nb.innerWideningRank() < 0
                && nb.meta().wideningRank() < 0
                && !nb.statements().isEmpty()
                && nb.statements().get(nb.statements().size() - 1).meta().kind()
                        == nb.meta().kind()) {
            boolean drop = b.fx.effectOf(nb).isRemovableIfUnused();
            return drop
                    ? AeGraphBuilder.Res.pure(nb, lastVal[0])
                    : b.pinStatementResult(nb, lastVal[0], state);
        }
        return b.freshOpaqueRes(nb, nb.meta().kind(), false, state);
    }

    private HirExpr visitBranchExpr(HirExpr branch, AeGraphState state) {
        if (branch == null) return null;
        if (branch instanceof HirExpr.Block blk && !blk.isTransparentSingleExpr()) {
            return visitBlock(blk, state).expr();
        }
        List<HirExpr> wrapped = b.rewriteBody(List.of(branch), state, true);
        return wrapped.size() == 1 ? wrapped.get(0) : branch;
    }

    AeGraphBuilder.Res visitIf(HirExpr.If i, AeGraphState state) {
        AeGraphBuilder.Res cond = b.visit(i.cond(), state);
        b.canHoistInCurrentStmt = false;

        state.enterScope();
        state.applyBranchEqualities(cond.expr(), cond.valId(), true, b.fx);
        HirExpr nt = visitBranchExpr(i.thenBranch(), state);
        AeGraphState.ScopeFrame thenFrame = state.exitScope();

        state.enterScope();
        if (i.elseBranch() != null) {
            state.applyBranchEqualities(cond.expr(), cond.valId(), false, b.fx);
        }
        HirExpr ne = visitBranchExpr(i.elseBranch(), state);
        AeGraphState.ScopeFrame elseFrame = state.exitScope();

        state.absorbBranchEffects(thenFrame);
        state.absorbBranchEffects(elseFrame);
        b.currentStmtHasPriorEffect = true;

        HirExpr.If rebuilt =
                (cond.expr() == i.cond() && nt == i.thenBranch() && ne == i.elseBranch())
                        ? i
                        : new HirExpr.If(cond.expr(), nt, ne, i.meta());
        HirExpr pruned = HirConstFolder.tryPruneIf(rebuilt);
        if (pruned != null) {
            b.rewrites[0]++;
            return b.freshOpaqueRes(pruned, pruned.meta().kind(), false, state);
        }
        return b.freshOpaqueRes(rebuilt, rebuilt.meta().kind(), false, state);
    }

    AeGraphBuilder.Res visitMatch(HirExpr.Match m, AeGraphState state) {
        AeGraphBuilder.Res scrut = b.visit(m.scrutinee(), state);
        b.canHoistInCurrentStmt = false;

        boolean changed = scrut.expr() != m.scrutinee();
        List<HirExpr.MatchArm> narms = new ArrayList<>(m.arms().size());
        List<AeGraphState.ScopeFrame> branchFrames = new ArrayList<>();
        for (HirExpr.MatchArm arm : m.arms()) {
            state.enterScope();
            HirPattern np =
                    HirRewriter.rewritePattern(
                            arm.pattern(), child -> b.visit(child, state).expr());
            for (HirVar bv : arm.boundVars()) state.bumpVar(bv.id());
            HirExpr ng = arm.guard() != null ? b.visit(arm.guard(), state).expr() : null;
            HirExpr nb = b.visit(arm.body(), state).expr();
            branchFrames.add(state.exitScope());
            if (np != arm.pattern() || ng != arm.guard() || nb != arm.body()) {
                changed = true;
                narms.add(
                        new HirExpr.MatchArm(
                                np, arm.boundVars(), ng, nb, arm.bodyWideningRank(), arm.line()));
            } else {
                narms.add(arm);
            }
        }
        HirExpr.MatchElse ne = m.elseArm();
        if (ne != null) {
            state.enterScope();
            if (ne.var() != null) state.bumpVar(ne.var().id());
            HirExpr neb = b.visit(ne.body(), state).expr();
            branchFrames.add(state.exitScope());
            if (neb != ne.body()) {
                changed = true;
                ne = new HirExpr.MatchElse(ne.var(), neb, ne.bodyWideningRank(), ne.line());
            }
        }
        for (AeGraphState.ScopeFrame bf : branchFrames) {
            state.absorbBranchEffects(bf);
        }
        b.currentStmtHasPriorEffect = true;

        HirExpr.Match rebuilt =
                changed
                        ? new HirExpr.Match(
                                scrut.expr(), m.scrutineeVar(), narms, ne, m.exhaustive(), m.meta())
                        : m;
        HirExpr unwrappedScrut = HirRewriter.unwrapTransparent(rebuilt.scrutinee());
        if (unwrappedScrut instanceof HirExpr.Const sc && rebuilt.meta().checkedType() == null) {
            HirExpr folded = HirConstFolder.tryFoldConstMatch(sc, rebuilt, b.module);
            if (folded != null) {
                b.rewrites[0]++;
                return b.freshOpaqueRes(folded, folded.meta().kind(), false, state);
            }
        }
        if (unwrappedScrut instanceof HirExpr.EnumConstRef ecr
                && rebuilt.meta().checkedType() == null) {
            HirExpr folded = HirEnumOpt.tryFoldEnumMatch(ecr, rebuilt, b.module);
            if (folded != null) {
                b.rewrites[0]++;
                return b.visit(folded, state);
            }
        }
        return b.freshOpaqueRes(rebuilt, rebuilt.meta().kind(), false, state);
    }

    AeGraphBuilder.Res visitWhile(HirExpr.While w, AeGraphState state) {
        Set<Integer> loopMod = new HashSet<>();
        HirPurity.collectModifiedVars(w.cond(), loopMod);
        HirPurity.collectModifiedVars(w.body(), loopMod);
        state.bumpVars(loopMod);
        AeGraphExtractor.applySubtreeWriteBarriers(w.cond(), b.fx, state);
        AeGraphExtractor.applySubtreeWriteBarriers(w.body(), b.fx, state);

        b.canHoistInCurrentStmt = false;
        state.enterScope();
        HirExpr nc = b.visit(w.cond(), state).expr();
        HirExpr nb = b.visit(w.body(), state).expr();
        AeGraphState.ScopeFrame loopFrame = state.exitScope();
        state.absorbBranchEffects(loopFrame);
        b.currentStmtHasPriorEffect = true;

        HirExpr.While rebuilt =
                (nc == w.cond() && nb == w.body()) ? w : new HirExpr.While(nc, nb, w.meta());
        return b.freshOpaqueRes(rebuilt, rebuilt.meta().kind(), false, state);
    }

    AeGraphBuilder.Res visitFor(HirExpr.For f, AeGraphState state) {
        HirExpr ni = f.iterable() != null ? b.visit(f.iterable(), state).expr() : null;
        HirExpr.CountedRangeLoop cr = f.countedRange();
        HirExpr.CountedRangeLoop ncr = cr;
        if (cr != null) {
            HirExpr ns = b.visit(cr.start(), state).expr();
            HirExpr ne = b.visit(cr.end(), state).expr();
            HirExpr nk = cr.step() != null ? b.visit(cr.step(), state).expr() : null;
            if (ns != cr.start() || ne != cr.end() || nk != cr.step()) {
                ncr =
                        new HirExpr.CountedRangeLoop(
                                ns, ne, nk, cr.inclusive(), cr.descending(), cr.elemKind());
            }
        }
        Set<Integer> loopMod = new HashSet<>();
        if (f.loopVar() != null) loopMod.add(f.loopVar().id());
        for (HirExpr s : f.body()) HirPurity.collectModifiedVars(s, loopMod);
        state.bumpVars(loopMod);
        if (f.countedRange() == null
                && f.target() != null
                && f.target().kind() != LoweringTargets.ForKind.ARRAY
                && f.target().kind() != LoweringTargets.ForKind.COUNTED_RANGE
                && (!f.meta().effects().isHermetic()
                        || f.target().kind() != LoweringTargets.ForKind.JAVA_ITERABLE)) {
            b.noteEffect(IrEffect.IMPURE_THROW, state);
        }
        for (HirExpr s : f.body()) AeGraphExtractor.applySubtreeWriteBarriers(s, b.fx, state);

        b.canHoistInCurrentStmt = false;
        state.enterScope();
        List<HirExpr> nb = b.rewriteBody(f.body(), state, true);
        AeGraphState.ScopeFrame loopFrame = state.exitScope();
        state.absorbBranchEffects(loopFrame);
        b.currentStmtHasPriorEffect = true;

        HirExpr.For rebuilt =
                (ni == f.iterable() && ncr == cr && nb == f.body())
                        ? f
                        : new HirExpr.For(
                                ni,
                                f.target(),
                                f.loopVar(),
                                f.bodyDeclaredVars(),
                                nb,
                                f.bodyWideningRank(),
                                f.elemSamTarget(),
                                ncr,
                                f.meta());
        return b.freshOpaqueRes(rebuilt, rebuilt.meta().kind(), false, state);
    }

    AeGraphBuilder.Res visitTry(HirExpr.Try t, AeGraphState state) {
        state.enterScope();
        List<HirExpr> ntb = b.rewriteBody(t.tryBody(), state, true);
        AeGraphState.ScopeFrame tryFrame = state.exitScope();

        Set<Integer> tryMod = new HashSet<>();
        for (HirExpr s : t.tryBody()) HirPurity.collectModifiedVars(s, tryMod);

        List<HirExpr.HirCatch> ncs = null;
        List<AeGraphState.ScopeFrame> catchFrames = new ArrayList<>();
        for (int idx = 0; idx < t.catches().size(); idx++) {
            HirExpr.HirCatch cc = t.catches().get(idx);
            state.enterScope();
            state.bumpVars(tryMod);
            for (IrEffect bar : tryFrame.writeBarriers()) state.applyMemoryBarrier(bar);
            if (cc.var() != null) state.bumpVar(cc.var().id());
            List<HirExpr> ncb = b.rewriteBody(cc.body(), state, true);
            catchFrames.add(state.exitScope());
            if (ncb != cc.body()) {
                if (ncs == null) ncs = new ArrayList<>(t.catches());
                ncs.set(
                        idx,
                        new HirExpr.HirCatch(
                                cc.var(),
                                cc.target(),
                                ncb,
                                cc.declaredVars(),
                                cc.opensNamespaceScope(),
                                cc.declaredNames(),
                                cc.wideningRank(),
                                cc.line()));
            }
        }

        state.absorbBranchEffects(tryFrame);
        for (AeGraphState.ScopeFrame cf : catchFrames) state.absorbBranchEffects(cf);

        List<HirExpr> nfb = t.finallyBody();
        if (t.hasFinally()) {
            state.enterScope();
            nfb = b.rewriteBody(t.finallyBody(), state, true);
            AeGraphState.ScopeFrame finFrame = state.exitScope();
            state.absorbBranchEffects(finFrame);
        }
        b.currentStmtHasPriorEffect = true;

        HirExpr.Try rebuilt =
                (ntb == t.tryBody() && ncs == null && nfb == t.finallyBody())
                        ? t
                        : new HirExpr.Try(
                                ntb,
                                t.tryDeclaredVars(),
                                t.tryOpensNamespaceScope(),
                                t.tryDeclaredNames(),
                                t.tryWideningRank(),
                                ncs != null ? ncs : t.catches(),
                                nfb,
                                t.finallyDeclaredVars(),
                                t.finallyOpensNamespaceScope(),
                                t.finallyDeclaredNames(),
                                t.finallyNothrow(),
                                t.hasFinally(),
                                t.meta());
        return b.freshOpaqueRes(rebuilt, rebuilt.meta().kind(), false, state);
    }

    AeGraphBuilder.Res visitLogic(HirExpr.Logic l, AeGraphState state) {
        AeGraphBuilder.Res left = b.visit(l.left(), state);
        b.canHoistInCurrentStmt = false;
        state.enterScope();
        HirExpr nr = b.visit(l.right(), state).expr();
        AeGraphState.ScopeFrame rightFrame = state.exitScope();
        state.absorbBranchEffects(rightFrame);
        HirExpr.Logic cur =
                (left.expr() == l.left() && nr == l.right())
                        ? l
                        : new HirExpr.Logic(l.op(), left.expr(), nr, l.rightNarrowed(), l.meta());
        HirExpr folded = HirConstFolder.tryFoldLogic(cur);
        if (folded != null) {
            b.rewrites[0]++;
            return b.visit(folded, state);
        }
        return b.freshOpaqueRes(cur, cur.meta().kind(), false, state);
    }

    AeGraphBuilder.Res visitSafeCall(HirExpr.SafeCall sc, AeGraphState state) {
        AeGraphBuilder.Res recv = b.visit(sc.receiver(), state);
        b.canHoistInCurrentStmt = false;
        state.enterScope();
        List<HirCallArg> newArgs = null;
        for (int i = 0; i < sc.args().size(); i++) {
            HirCallArg a = sc.args().get(i);
            HirExpr nv = b.visit(a.value(), state).expr();
            if (nv != a.value()) {
                if (newArgs == null) newArgs = new ArrayList<>(sc.args());
                newArgs.set(i, a.withValue(nv));
            }
        }
        AeGraphState.ScopeFrame argFrame = state.exitScope();
        state.absorbBranchEffects(argFrame);
        b.noteEffect(IrEffect.IMPURE_THROW, state);
        HirExpr.SafeCall rebuilt =
                (recv.expr() == sc.receiver() && newArgs == null)
                        ? sc
                        : new HirExpr.SafeCall(
                                recv.expr(),
                                sc.receiverText(),
                                sc.memberName(),
                                sc.selectorLine(),
                                sc.selectorCheckedType(),
                                newArgs != null ? newArgs : sc.args(),
                                sc.binding(),
                                sc.babbleSig(),
                                sc.callSite(),
                                sc.meta());
        return b.freshOpaqueRes(rebuilt, rebuilt.meta().kind(), false, state);
    }

    AeGraphBuilder.Res visitLiterally(HirExpr.Literally l, AeGraphState state) {
        Set<Integer> mod = new HashSet<>();
        HirPurity.collectModifiedVars(l.body(), mod);
        state.bumpVars(mod);
        AeGraphExtractor.applySubtreeWriteBarriers(l.body(), b.fx, state);
        b.noteEffect(IrEffect.IMPURE_THROW, state);
        b.canHoistInCurrentStmt = false;
        if (!mod.isEmpty()) {
            b.mutatedVarInStmt = true;
        }
        return b.freshOpaqueRes(l, l.meta().kind(), false, state);
    }
}
