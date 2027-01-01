package org.babblelang.opt.hir;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.ir.egraph.ENode;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirPattern;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.ir.hir.IrEffect;
import org.babblelang.opt.HirEffectAnalysis;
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
        AeGraphBuilder.Res[] lastRes = {null};
        List<AeGraphBuilder.Res> stmtRhs = new ArrayList<>(blk.statements().size());
        List<HirExpr> ns =
                b.rewriteStmtList(
                        blk.statements(), state, false, extraVars, lastVal, lastRes, stmtRhs);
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
        boolean prefixDeterministic = !nb.opensNamespaceScope();
        boolean allPrefixDroppable = true;
        List<AeGraphExtractor.SubExpr> blockObligations = new ArrayList<>();
        Set<Integer> localIds = null;
        if (!nb.declaredVars().isEmpty()) {
            localIds = new HashSet<>(nb.declaredVars().size());
            for (HirVar dv : nb.declaredVars()) {
                if (!dv.cell()) {
                    localIds.add(dv.id());
                }
            }
        }
        List<AeGraphExtractor.SubExpr> rawLastObs =
                lastRes[0] != null ? lastRes[0].unemittedNonDroppables() : List.of();
        int prefixLimit = Math.max(0, nb.statements().size() - 1);
        List<List<AeGraphExtractor.SubExpr>> keptPerStmt =
                prefixDeterministic
                        ? new ArrayList<>(Collections.nCopies(prefixLimit, null))
                        : List.of();
        if (prefixDeterministic && prefixLimit > 0) {
            boolean aligned = extraVars.isEmpty() && stmtRhs.size() == nb.statements().size();
            Set<Integer> neededVars = new HashSet<>();
            for (AeGraphExtractor.SubExpr sub : rawLastObs) {
                collectReferencedVars(sub.expr(), neededVars);
            }
            for (int i = prefixLimit - 1; i >= 0; i--) {
                HirExpr st = nb.statements().get(i);
                AeGraphBuilder.Res stRes = aligned ? stmtRhs.get(i) : null;
                if (st instanceof HirExpr.Def d
                        && d.var() != null
                        && localIds != null
                        && localIds.contains(d.var().id())) {
                    IrEffect initEff =
                            d.value() == null ? IrEffect.PURE_NOTHROW : b.fx.effectOf(d.value());
                    if (!initEff.isValueNumberable()) {
                        prefixDeterministic = false;
                        break;
                    }
                    boolean varNeeded = neededVars.contains(d.var().id());
                    if (varNeeded) {
                        if (d.value() == null
                                || !AeGraphBuilder.isNoOpWidening(
                                        d.var().primitiveKind(), d.meta().wideningRank())
                                || d.value().meta().kind() != d.var().primitiveKind()) {
                            prefixDeterministic = false;
                            break;
                        }
                        allPrefixDroppable = false;
                        int initValId = stRes != null ? stRes.valId() : -1;
                        int initCost = stRes != null ? stRes.exprCost() : 1;
                        keptPerStmt.set(
                                i,
                                List.of(
                                        b.newUnorderedBlockSubExpr(
                                                initValId, d.value(), d.var(), initCost)));
                        collectReferencedVars(d.value(), neededVars);
                    } else if (!initEff.isRemovableIfUnused()) {
                        allPrefixDroppable = false;
                        if (d.value() != null) {
                            List<AeGraphExtractor.SubExpr> obs =
                                    (stRes != null && !stRes.unemittedNonDroppables().isEmpty())
                                            ? stRes.unemittedNonDroppables()
                                            : List.of(
                                                    b.newUnorderedBlockSubExpr(
                                                            stRes != null ? stRes.valId() : -1,
                                                            d.value(),
                                                            null,
                                                            stRes != null ? stRes.exprCost() : 1));
                            keptPerStmt.set(i, obs);
                            for (AeGraphExtractor.SubExpr s : obs) {
                                collectReferencedVars(s.expr(), neededVars);
                            }
                        }
                    }
                    continue;
                }
                IrEffect stEff = b.fx.effectOf(st);
                if (!stEff.isValueNumberable()) {
                    prefixDeterministic = false;
                    break;
                }
                if (!stEff.isRemovableIfUnused()) {
                    allPrefixDroppable = false;
                    List<AeGraphExtractor.SubExpr> obs =
                            (stRes != null && !stRes.unemittedNonDroppables().isEmpty())
                                    ? stRes.unemittedNonDroppables()
                                    : List.of(
                                            b.newUnorderedBlockSubExpr(
                                                    stRes != null ? stRes.valId() : -1,
                                                    st,
                                                    null,
                                                    stRes != null ? stRes.exprCost() : 1));
                    keptPerStmt.set(i, obs);
                    for (AeGraphExtractor.SubExpr s : obs) {
                        collectReferencedVars(s.expr(), neededVars);
                    }
                }
            }
        }
        if (prefixDeterministic
                && lastVal[0] >= 0
                && nb.innerWideningRank() < 0
                && nb.meta().wideningRank() < 0
                && !nb.statements().isEmpty()
                && nb.statements().get(nb.statements().size() - 1).meta().kind()
                        == nb.meta().kind()) {
            boolean lastDroppable =
                    lastRes[0] != null
                            ? lastRes[0].exprDroppable()
                            : b.fx.effectOf(nb.statements().get(nb.statements().size() - 1))
                                    .isRemovableIfUnused();
            boolean drop =
                    allPrefixDroppable && lastDroppable && b.fx.effectOf(nb).isRemovableIfUnused();
            if (drop) {
                int cost = lastRes[0] != null ? lastRes[0].exprCost() : 1;
                int maxLeaf = lastRes[0] != null ? lastRes[0].maxLeafId() : lastVal[0];
                return AeGraphBuilder.Res.pure(nb, lastVal[0], cost, maxLeaf);
            }
            // An obligation may be emitted outside the block, where a store to one of its variables
            // has no slot.
            if (storesAnyVar(rawLastObs, nb.declaredVars())
                    || keptPerStmt.stream()
                            .anyMatch(kept ->
                                    kept != null && storesAnyVar(kept, nb.declaredVars()))) {
                return b.pinStatementResult(nb, lastVal[0], state);
            }
            int costSum = 0;
            for (int i = 0; i < prefixLimit; i++) {
                List<AeGraphExtractor.SubExpr> items = keptPerStmt.get(i);
                if (items == null) {
                    continue;
                }
                for (AeGraphExtractor.SubExpr s : items) {
                    AeGraphExtractor.SubExpr reseq = b.resequenceSubExpr(s);
                    blockObligations.add(reseq);
                    costSum += Math.max(1, reseq.cost());
                    if (reseq.valId() >= 0
                            && reseq.boundVar() == null
                            && (localIds == null || !readsOrWritesAnyVar(reseq.expr(), localIds))) {
                        b.registerStmtSubExprIfAbsent(reseq.valId(), reseq);
                    }
                }
            }
            if (!rawLastObs.isEmpty()) {
                for (AeGraphExtractor.SubExpr sub : rawLastObs) {
                    AeGraphExtractor.SubExpr reseq = b.resequenceSubExpr(sub);
                    blockObligations.add(reseq);
                    costSum += Math.max(1, reseq.cost());
                    if (reseq.valId() >= 0
                            && reseq.boundVar() == null
                            && (localIds == null || !readsOrWritesAnyVar(reseq.expr(), localIds))) {
                        b.registerStmtSubExprIfAbsent(reseq.valId(), reseq);
                    }
                }
            }
            if (blockObligations.isEmpty()) {
                return b.pinStatementResult(nb, lastVal[0], state);
            }
            int totalCost = Math.max(lastRes[0] != null ? lastRes[0].exprCost() : 1, costSum);
            return new AeGraphBuilder.Res(
                    nb,
                    lastVal[0],
                    lastVal[0],
                    false,
                    totalCost,
                    lastVal[0],
                    List.copyOf(blockObligations));
        }
        return b.freshOpaqueRes(nb, nb.meta().kind(), false, state);
    }

    private static void collectReferencedVars(HirExpr expr, Set<Integer> out) {
        if (expr == null) {
            return;
        }
        if (expr instanceof HirExpr.VarRead vr) {
            out.add(vr.var().id());
        } else if (expr instanceof HirExpr.VarAssign va) {
            out.add(va.var().id());
        }
        expr.forEachChild(c -> collectReferencedVars(c, out));
    }

    private static boolean storesAnyVar(List<AeGraphExtractor.SubExpr> subs, List<HirVar> vars) {
        if (vars.isEmpty()) {
            return false;
        }
        Set<Integer> ids = new HashSet<>();
        vars.forEach(v -> ids.add(v.id()));
        return subs.stream().anyMatch(s -> storesAnyVar(s.expr(), ids));
    }

    private static boolean storesAnyVar(HirExpr expr, Set<Integer> ids) {
        if (expr == null) {
            return false;
        }
        if ((expr instanceof HirExpr.Def d && d.var() != null && ids.contains(d.var().id()))
                || (expr instanceof HirExpr.VarAssign a && ids.contains(a.var().id()))) {
            return true;
        }
        boolean[] found = {false};
        expr.forEachChild(c -> found[0] |= storesAnyVar(c, ids));
        return found[0];
    }

    private static boolean readsOrWritesAnyVar(HirExpr expr, Set<Integer> ids) {
        if (expr == null || ids == null || ids.isEmpty()) {
            return false;
        }
        if (expr instanceof HirExpr.VarRead vr && ids.contains(vr.var().id())) {
            return true;
        }
        if (expr instanceof HirExpr.VarAssign va && ids.contains(va.var().id())) {
            return true;
        }
        boolean[] found = {false};
        expr.forEachChild(c -> {
            if (!found[0] && readsOrWritesAnyVar(c, ids)) {
                found[0] = true;
            }
        });
        return found[0];
    }

    static boolean samePureExpr(HirExpr a, HirExpr b) {
        HirExpr ua = HirRewriter.unwrapTransparent(a);
        HirExpr ub = HirRewriter.unwrapTransparent(b);
        if (ua == ub) {
            return true;
        }
        if (ua == null || ub == null || ua.getClass() != ub.getClass()) {
            return false;
        }
        return switch (ua) {
            case HirExpr.Const ca -> {
                HirExpr.Const cb = (HirExpr.Const) ub;
                yield ca.meta().kind() == cb.meta().kind()
                        && java.util.Objects.equals(ca.value(), cb.value());
            }
            case HirExpr.VarRead va -> {
                HirExpr.VarRead vb = (HirExpr.VarRead) ub;
                yield !va.var().isCaptured()
                        && !va.var().cell()
                        && va.var().id() == vb.var().id()
                        && va.meta().kind() == vb.meta().kind();
            }
            case HirExpr.ThisRef ta -> {
                HirExpr.ThisRef tb = (HirExpr.ThisRef) ub;
                yield ta.enclosingClassId() == tb.enclosingClassId();
            }
            case HirExpr.EnumConstRef ea -> {
                HirExpr.EnumConstRef eb = (HirExpr.EnumConstRef) ub;
                yield ea.receiver() == null
                        && eb.receiver() == null
                        && ea.classId() == eb.classId()
                        && ea.ordinal() == eb.ordinal();
            }
            case HirExpr.NameRead na -> {
                HirExpr.NameRead nb = (HirExpr.NameRead) ub;
                yield na.finalBinding()
                        && nb.finalBinding()
                        && na.definitelyDefined()
                        && nb.definitelyDefined()
                        && na.name().equals(nb.name());
            }
            case HirExpr.Unary u1 -> {
                HirExpr.Unary u2 = (HirExpr.Unary) ub;
                yield u1.op() == u2.op()
                        && u1.meta().kind() == u2.meta().kind()
                        && samePureExpr(u1.operand(), u2.operand());
            }
            case HirExpr.Binary b1 -> {
                HirExpr.Binary b2 = (HirExpr.Binary) ub;
                yield b1.op() == b2.op()
                        && b1.meta().kind() == b2.meta().kind()
                        && samePureExpr(b1.left(), b2.left())
                        && samePureExpr(b1.right(), b2.right());
            }
            default -> false;
        };
    }

    private static void collectReadVars(HirExpr expr, Set<Integer> out) {
        if (expr == null) {
            return;
        }
        if (expr instanceof HirExpr.VarRead vr) {
            out.add(vr.var().id());
        }
        expr.forEachChild(c -> collectReadVars(c, out));
    }

    private AeGraphBuilder.Res visitBranchRes(HirExpr branch, AeGraphState state) {
        if (branch == null) return null;
        if (branch instanceof HirExpr.Block blk && !blk.isTransparentSingleExpr()) {
            return visitBlock(blk, state);
        }
        int[] lastVal = {-1};
        AeGraphBuilder.Res[] lastRes = {null};
        List<HirExpr> wrapped =
                b.rewriteStmtList(
                        List.of(branch), state, true, new ArrayList<>(), lastVal, lastRes);
        if (wrapped.size() == 1 && lastRes[0] != null && wrapped.get(0) == lastRes[0].expr()) {
            return lastRes[0];
        }
        HirExpr expr = wrapped.size() == 1 ? wrapped.get(0) : branch;
        return b.freshOpaqueRes(expr, expr.meta().kind(), false, state);
    }

    AeGraphBuilder.Res visitIf(HirExpr.If i, AeGraphState state) {
        AeGraphBuilder.Res cond = b.visit(i.cond(), state);
        b.canHoistInCurrentStmt = false;

        state.enterScope();
        state.applyBranchEqualities(cond.expr(), cond.valId(), true, b.fx);
        AeGraphBuilder.Res thenRes = visitBranchRes(i.thenBranch(), state);
        HirExpr nt = thenRes != null ? thenRes.expr() : null;
        AeGraphState.ScopeFrame thenFrame = state.exitScope();

        state.enterScope();
        if (i.elseBranch() != null) {
            state.applyBranchEqualities(cond.expr(), cond.valId(), false, b.fx);
        }
        AeGraphBuilder.Res elseRes = visitBranchRes(i.elseBranch(), state);
        HirExpr ne = elseRes != null ? elseRes.expr() : null;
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
        AeGraphBuilder.Res foldedSame =
                tryFoldSameBranchIf(rebuilt, cond, thenRes, elseRes, thenFrame, elseFrame, state);
        if (foldedSame != null) {
            b.rewrites[0]++;
            return foldedSame;
        }
        return b.freshOpaqueRes(rebuilt, rebuilt.meta().kind(), false, state);
    }

    private AeGraphBuilder.Res tryFoldSameBranchIf(
            HirExpr.If rebuilt,
            AeGraphBuilder.Res cond,
            AeGraphBuilder.Res thenRes,
            AeGraphBuilder.Res elseRes,
            AeGraphState.ScopeFrame thenFrame,
            AeGraphState.ScopeFrame elseFrame,
            AeGraphState state) {
        if (thenRes == null
                || elseRes == null
                || !thenRes.exprDroppable()
                || !elseRes.exprDroppable()
                || !thenFrame.writeBarriers().isEmpty()
                || !elseFrame.writeBarriers().isEmpty()
                || !thenFrame.modifiedVars().isEmpty()
                || !elseFrame.modifiedVars().isEmpty()
                || rebuilt.meta().checkedType() != null
                || rebuilt.meta().wideningRank() >= 0) {
            return null;
        }
        HirExpr nt = thenRes.expr();
        HirExpr ne = elseRes.expr();
        if (nt == null
                || ne == null
                || nt.meta().wideningRank() >= 0
                || ne.meta().wideningRank() >= 0
                || nt.meta().kind() != rebuilt.meta().kind()
                || ne.meta().kind() != rebuilt.meta().kind()
                || nt.meta().stringType() != rebuilt.meta().stringType()
                || ne.meta().stringType() != rebuilt.meta().stringType()) {
            return null;
        }
        int tv = thenRes.valId();
        int ev = elseRes.valId();
        if (tv < 0 || ev < 0 || !state.graph.isDroppable(tv) || !state.graph.isDroppable(ev)) {
            return null;
        }
        int tf = state.graph.find(tv);
        int ef = state.graph.find(ev);
        ENode tc = state.graph.constantOf(tf);
        ENode ec = state.graph.constantOf(ef);
        if (tf != ef && (tc == null || !tc.equals(ec)) && !samePureExpr(nt, ne)) {
            return null;
        }
        IrEffect xEff = b.fx.effectOf(nt);
        if (!xEff.isRemovableIfUnused()) {
            return null;
        }
        Set<Integer> condMod = new HashSet<>();
        HirEffectAnalysis.collectModifiedVars(cond.expr(), condMod);
        if (!condMod.isEmpty()) {
            Set<Integer> xReads = new HashSet<>();
            collectReadVars(nt, xReads);
            if (!Collections.disjoint(condMod, xReads)) {
                return null;
            }
        }
        IrEffect condEff = b.fx.effectOf(cond.expr());
        if (xEff.kind() == IrEffect.Kind.READ && condEff.isMemoryBarrierFor(xEff.alias())) {
            return null;
        }
        if (cond.exprDroppable()
                && cond.unemittedNonDroppables().isEmpty()
                && condEff.isRemovableIfUnused()) {
            return AeGraphBuilder.Res.pure(nt, tf, thenRes.exprCost(), thenRes.maxLeafId());
        }
        HirVar discardVar =
                new HirVar(
                        b.nextVarId[0]++,
                        "_",
                        VariableKind.DEFINITION,
                        b.ownerMethodId,
                        cond.expr().meta().kind(),
                        false,
                        false,
                        false,
                        true);
        HirExpr discardDef =
                new HirExpr.Def(
                        "_",
                        new LoweringTargets.DefTarget(LoweringTargets.DefKind.LEXICAL, -1),
                        discardVar,
                        cond.expr(),
                        cond.expr().meta().withWideningRank(-1));
        HirExpr.Block seq =
                new HirExpr.Block(
                        List.of(discardDef, nt),
                        false,
                        new String[0],
                        List.of(discardVar),
                        -1,
                        rebuilt.meta().withWideningRank(-1));
        if (condEff.isValueNumberable()) {
            List<AeGraphExtractor.SubExpr> obs =
                    cond.unemittedNonDroppables().isEmpty()
                            ? List.of(b.newBlockSubExpr(cond.expr(), null))
                            : cond.unemittedNonDroppables();
            return new AeGraphBuilder.Res(seq, tf, tf, false, 1, tf, obs);
        }
        return b.pinStatementResult(seq, tf, state);
    }

    AeGraphBuilder.Res visitMatch(HirExpr.Match m, AeGraphState state) {
        AeGraphBuilder.Res scrut = b.visit(m.scrutinee(), state);
        b.canHoistInCurrentStmt = false;
        AeGraphBuilder.StmtExprSnapshot snap = b.snapshotStmtExprState();

        boolean changed = scrut.expr() != m.scrutinee();
        List<HirExpr.MatchArm> narms = new ArrayList<>(m.arms().size());
        List<AeGraphState.ScopeFrame> branchFrames = new ArrayList<>();
        for (HirExpr.MatchArm arm : m.arms()) {
            b.restoreStmtExprState(snap, false);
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
            b.restoreStmtExprState(snap, false);
            state.enterScope();
            if (ne.var() != null) state.bumpVar(ne.var().id());
            HirExpr neb = b.visit(ne.body(), state).expr();
            branchFrames.add(state.exitScope());
            if (neb != ne.body()) {
                changed = true;
                ne = new HirExpr.MatchElse(ne.var(), neb, ne.bodyWideningRank(), ne.line());
            }
        }
        b.restoreStmtExprState(snap, false);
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
        HirEffectAnalysis.collectModifiedVars(w.cond(), loopMod);
        HirEffectAnalysis.collectModifiedVars(w.body(), loopMod);
        state.bumpVars(loopMod);
        AeGraphExtractor.applySubtreeWriteBarriers(w.cond(), b.fx, state);
        AeGraphExtractor.applySubtreeWriteBarriers(w.body(), b.fx, state);

        b.canHoistInCurrentStmt = false;
        AeGraphBuilder.StmtExprSnapshot snap = b.snapshotStmtExprState();
        b.restoreStmtExprState(snap, true);
        state.enterScope();
        HirExpr nc = b.visit(w.cond(), state).expr();
        b.restoreStmtExprState(snap, true);
        HirExpr nb = b.visit(w.body(), state).expr();
        AeGraphState.ScopeFrame loopFrame = state.exitScope();
        b.restoreStmtExprState(snap, false);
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
        for (HirExpr s : f.body()) HirEffectAnalysis.collectModifiedVars(s, loopMod);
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
        for (HirExpr s : t.tryBody()) HirEffectAnalysis.collectModifiedVars(s, tryMod);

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
        AeGraphBuilder.StmtExprSnapshot snap = b.snapshotStmtExprState();
        state.enterScope();
        HirExpr nr = b.visit(l.right(), state).expr();
        AeGraphState.ScopeFrame rightFrame = state.exitScope();
        b.restoreStmtExprState(snap, false);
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

    AeGraphBuilder.Res visitSafeCall(HirExpr.Call sc, HirCallTarget.Safe tgt, AeGraphState state) {
        AeGraphBuilder.Res recv = b.visit(sc.receiver(), state);
        b.canHoistInCurrentStmt = false;
        AeGraphBuilder.StmtExprSnapshot snap = b.snapshotStmtExprState();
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
        b.restoreStmtExprState(snap, false);
        state.absorbBranchEffects(argFrame);
        b.noteEffect(IrEffect.IMPURE_THROW, state);
        HirExpr.Call rebuilt =
                sc.withReceiverAndArgs(recv.expr(), newArgs != null ? newArgs : sc.args());
        return b.freshOpaqueRes(rebuilt, rebuilt.meta().kind(), false, state);
    }

    AeGraphBuilder.Res visitLiterally(HirExpr.Literally l, AeGraphState state) {
        Set<Integer> mod = new HashSet<>();
        HirEffectAnalysis.collectModifiedVars(l.body(), mod);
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
