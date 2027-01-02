package org.babblelang.opt.hir.ad;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirVar;

/**
 * Reverse-mode structured control-flow lowering ({@link HirExpr.If}, {@link HirExpr.Match}, and
 * {@link HirExpr.While} loop tape snapshots) for {@link HirAdVjpWorker} ({@code BIP107-I4}).
 */
final class HirAdVjpControlFlow {

    private HirAdVjpControlFlow() {}

    static HirExpr lowerIf(
            HirAdVjpWorker w, HirExpr.If iff, List<HirExpr> fwd, List<Runnable> rev) {
        int line = iff.meta().line();
        PrimitiveKind kind = iff.meta().kind();
        HirVar condVar = w.lowerToTempVar(iff.cond(), fwd, rev);
        HirVar brFlag = w.ctx.freshVar(w.fnId, "$vbr", PrimitiveKind.INT, true, w.declVars);
        fwd.add(HirAdContext.def(brFlag, HirAdContext.constInt(0, line), line));

        List<HirExpr> thenFwd = new ArrayList<>();
        List<Runnable> thenRev = new ArrayList<>();
        thenFwd.add(HirAdContext.assign(brFlag, HirAdContext.constInt(1, line), line));
        HirVar thenRes = w.lowerToTempVar(iff.thenBranch(), thenFwd, thenRev);
        thenFwd.add(HirAdContext.coerceToKind(HirAdContext.varRead(thenRes, line), kind, line));

        HirExpr elseExpr =
                iff.elseBranch() != null ? iff.elseBranch() : HirAdContext.constNull(line);
        List<HirExpr> elseFwd = new ArrayList<>();
        List<Runnable> elseRev = new ArrayList<>();
        HirVar elseRes = w.lowerToTempVar(elseExpr, elseFwd, elseRev);
        elseFwd.add(HirAdContext.coerceToKind(HirAdContext.varRead(elseRes, line), kind, line));

        HirExpr primalIf =
                new HirExpr.If(
                        HirAdContext.varRead(condVar, line),
                        HirAdContext.block(thenFwd, List.of(), kind, line),
                        HirAdContext.block(elseFwd, List.of(), kind, line),
                        iff.meta());
        HirVar outVar =
                w.activity.isActive(iff)
                        ? w.freshActiveOutVar(iff, primalIf, fwd)
                        : w.defPlainTemp(primalIf, kind, fwd, line);

        rev.add(() -> {
            List<HirExpr> thenBwd = new ArrayList<>();
            List<HirExpr> elseBwd = new ArrayList<>();
            w.emitAlternatives(
                    List.of(
                            () -> {
                                w.accumulateCotOf(outVar, thenRes, w.activeBwdSink, line);
                                w.runRevList(thenRev, w.activeBwdSink);
                            },
                            () -> {
                                w.accumulateCotOf(outVar, elseRes, w.activeBwdSink, line);
                                w.runRevList(elseRev, w.activeBwdSink);
                            }),
                    List.of(thenBwd, elseBwd));

            if (thenBwd.size() + elseBwd.size() > 0) {
                w.activeBwdSink.add(
                        new HirExpr.If(
                                HirAdContext.intBin(
                                        HirExpr.BinaryOp.EQ,
                                        HirAdContext.varRead(brFlag, line),
                                        HirAdContext.constInt(1, line),
                                        line),
                                HirAdContext.block(thenBwd, List.of(), PrimitiveKind.NONE, line),
                                HirAdContext.block(elseBwd, List.of(), PrimitiveKind.NONE, line),
                                HirAdContext.meta(line, PrimitiveKind.NONE)));
            }
        });
        return HirAdContext.varRead(outVar, line);
    }

    static HirExpr lowerTry(
            HirAdVjpWorker w, HirExpr.Try tr, List<HirExpr> fwd, List<Runnable> rev) {
        int line = tr.meta().line();
        PrimitiveKind kind = tr.meta().kind();
        HirVar armFlag = w.ctx.freshVar(w.fnId, "$vtry", PrimitiveKind.INT, true, w.declVars);
        fwd.add(HirAdContext.def(armFlag, HirAdContext.constInt(0, line), line));

        List<HirExpr> tryFwd = new ArrayList<>();
        List<Runnable> tryRev = new ArrayList<>();
        HirVar tryRes = lowerStmtListToTempVar(w, tr.tryBody(), tryFwd, tryRev, line);
        tryFwd.add(HirAdContext.assign(armFlag, HirAdContext.constInt(1, line), line));
        tryFwd.add(HirAdContext.coerceToKind(HirAdContext.varRead(tryRes, line), kind, line));

        List<HirExpr.HirCatch> catches = new ArrayList<>(tr.catches().size());
        List<HirVar> catchRes = new ArrayList<>(tr.catches().size());
        List<List<Runnable>> catchRevs = new ArrayList<>(tr.catches().size());
        for (int i = 0; i < tr.catches().size(); i++) {
            HirExpr.HirCatch c = tr.catches().get(i);
            List<HirExpr> cFwd = new ArrayList<>();
            List<Runnable> cRev = new ArrayList<>();
            HirVar cVar = lowerStmtListToTempVar(w, c.body(), cFwd, cRev, c.line());
            cFwd.add(
                    HirAdContext.assign(armFlag, HirAdContext.constInt(2 + i, c.line()), c.line()));
            cFwd.add(
                    HirAdContext.coerceToKind(
                            HirAdContext.varRead(cVar, c.line()), kind, c.line()));
            catches.add(
                    new HirExpr.HirCatch(
                            c.var(),
                            c.target(),
                            cFwd,
                            List.of(),
                            false,
                            new String[0],
                            -1,
                            c.line()));
            catchRes.add(cVar);
            catchRevs.add(cRev);
        }

        List<HirExpr> finFwd = new ArrayList<>();
        List<Runnable> finRev = new ArrayList<>();
        if (tr.hasFinally() && !tr.finallyBody().isEmpty()) {
            HirExpr finTail = w.lowerStmtList(tr.finallyBody(), finFwd, finRev, line);
            if (!(finTail instanceof HirExpr.VarRead || finTail instanceof HirExpr.Const)) {
                finFwd.add(finTail);
            }
        }

        HirExpr primalTry =
                new HirExpr.Try(
                        tryFwd,
                        List.of(),
                        false,
                        new String[0],
                        -1,
                        catches,
                        finFwd,
                        List.of(),
                        false,
                        new String[0],
                        tr.finallyNothrow(),
                        tr.hasFinally(),
                        tr.meta());
        HirVar outVar =
                w.activity.isActive(tr)
                        ? w.freshActiveOutVar(tr, primalTry, fwd)
                        : w.defPlainTemp(primalTry, kind, fwd, line);

        rev.add(() -> {
            w.runRevList(finRev, w.activeBwdSink);
            List<Runnable> emitters = new ArrayList<>(1 + catchRes.size());
            List<List<HirExpr>> codes = new ArrayList<>(1 + catchRes.size());
            List<HirExpr> tryBwd = new ArrayList<>();
            emitters.add(() -> {
                w.accumulateCotOf(outVar, tryRes, w.activeBwdSink, line);
                w.runRevList(tryRev, w.activeBwdSink);
            });
            codes.add(tryBwd);
            for (int i = 0; i < catchRes.size(); i++) {
                int idx = i;
                List<HirExpr> cBwd = new ArrayList<>();
                emitters.add(() -> {
                    w.accumulateCotOf(outVar, catchRes.get(idx), w.activeBwdSink, line);
                    w.runRevList(catchRevs.get(idx), w.activeBwdSink);
                });
                codes.add(cBwd);
            }
            w.emitAlternatives(emitters, codes);
            HirExpr chain = HirAdContext.constNull(line);
            for (int i = codes.size() - 1; i >= 0; i--) {
                List<HirExpr> armBwd = codes.get(i);
                if (armBwd.isEmpty() && chain instanceof HirExpr.Const) {
                    continue;
                }
                chain =
                        new HirExpr.If(
                                HirAdContext.intBin(
                                        HirExpr.BinaryOp.EQ,
                                        HirAdContext.varRead(armFlag, line),
                                        HirAdContext.constInt(1 + i, line),
                                        line),
                                HirAdContext.block(armBwd, List.of(), PrimitiveKind.NONE, line),
                                chain,
                                HirAdContext.meta(line, PrimitiveKind.NONE));
            }
            if (!(chain instanceof HirExpr.Const)) {
                w.activeBwdSink.add(chain);
            }
        });
        return HirAdContext.varRead(outVar, line);
    }

    private static HirVar lowerStmtListToTempVar(
            HirAdVjpWorker w,
            List<HirExpr> stmts,
            List<HirExpr> fwd,
            List<Runnable> rev,
            int fallbackLine) {
        if (stmts.isEmpty()) {
            return w.defPlainTemp(
                    HirAdContext.constNull(fallbackLine), PrimitiveKind.NONE, fwd, fallbackLine);
        }
        for (int i = 0; i < stmts.size() - 1; i++) {
            HirExpr r = w.lowerExpr(stmts.get(i), fwd, rev);
            if (!(r instanceof HirExpr.VarRead || r instanceof HirExpr.Const)) {
                fwd.add(r);
            }
        }
        return w.lowerToTempVar(stmts.getLast(), fwd, rev);
    }

    static HirExpr lowerWhile(
            HirAdVjpWorker w, HirExpr.While wh, List<HirExpr> fwd, List<Runnable> rev) {
        int line = wh.meta().line();
        HirVar tapeVar = w.ctx.freshVar(w.fnId, "$loopTape", PrimitiveKind.NONE, false, w.declVars);
        fwd.add(HirAdContext.def(tapeVar, HirAdContext.listNewEmpty(line), line));

        int varsBefore = w.declVars.size();
        List<HirExpr> condStmts = new ArrayList<>();
        HirExpr condVal = w.lowerExpr(wh.cond(), condStmts, new ArrayList<>());
        condStmts.add(condVal);
        HirExpr fullCond = HirAdContext.block(condStmts, List.of(), PrimitiveKind.BOOL, line);

        List<HirExpr> bodyFwd = new ArrayList<>();
        List<Runnable> bodyRev = new ArrayList<>();
        w.lowerExpr(wh.body(), bodyFwd, bodyRev);

        Set<Integer> bodyLocalIds = new HashSet<>();
        for (int i = varsBefore; i < w.declVars.size(); i++) {
            bodyLocalIds.add(w.declVars.get(i).id());
        }
        collectDefinedVarIds(bodyFwd, bodyLocalIds);

        Set<Integer> branchScopedVarIds = new HashSet<>();
        for (HirExpr st : bodyFwd) {
            collectBranchScopedVarIds(st, false, branchScopedVarIds);
        }
        bodyLocalIds.addAll(branchScopedVarIds);

        List<HirExpr> bodyBwd = w.emitLoopBody(bodyRev, bodyLocalIds, line);

        Set<Integer> mutatedInBody = new HashSet<>(bodyLocalIds);
        collectMutatedVarIds(bodyFwd, mutatedInBody);
        Set<Integer> cotVarIds = new HashSet<>();
        for (HirVar cv : w.cotVars.values()) {
            cotVarIds.add(cv.id());
        }
        LinkedHashSet<HirVar> snapSet = new LinkedHashSet<>();
        Set<Integer> definedInBwd = new HashSet<>(cotVarIds);
        collectDefinedVarIds(bodyBwd, definedInBwd);
        for (HirExpr st : bodyBwd) {
            collectReadVars(st, mutatedInBody, definedInBwd, snapSet);
        }
        List<HirVar> snapVars = new ArrayList<>(snapSet);

        // Any snapVar defined inside an If/Match/nested-While branch is not guaranteed live at the
        // end of bodyFwd on untaken paths (failing -O1 slot coloring / JVM stackmap verification).
        // Hoist a default-initialized iteration capture local `$lcap_*` for each such variable.
        Map<Integer, HirVar> branchCapMap = new HashMap<>();
        List<HirExpr> capPrologue = new ArrayList<>();
        for (HirVar sv : snapVars) {
            if (branchScopedVarIds.contains(sv.id())) {
                HirVar cap =
                        w.ctx.freshVar(
                                w.fnId, "$lcap_" + sv.name(), sv.primitiveKind(), true, w.declVars);
                branchCapMap.put(sv.id(), cap);
                capPrologue.add(
                        HirAdContext.def(cap, defaultInitValue(sv.primitiveKind(), line), line));
            }
        }
        if (!branchCapMap.isEmpty()) {
            List<HirExpr> instrumented = new ArrayList<>(capPrologue.size() + bodyFwd.size() + 1);
            instrumented.addAll(capPrologue);
            for (HirExpr st : bodyFwd) {
                instrumented.add(instrumentBranchCaptures(st, branchCapMap));
            }
            bodyFwd = instrumented;
        }

        Map<Integer, HirVar> restoreMap = new HashMap<>();
        List<HirExpr> frameElems = new ArrayList<>(snapVars.size());
        for (HirVar sv : snapVars) {
            HirVar slot =
                    w.ctx.freshVar(
                            w.fnId, "$snap_" + sv.name(), sv.primitiveKind(), true, w.declVars);
            HirVar frameSrc = branchCapMap.getOrDefault(sv.id(), sv);
            frameElems.add(HirAdContext.varRead(frameSrc, line));
            restoreMap.put(sv.id(), slot);
        }
        bodyFwd.add(
                HirAdContext.listAdd(
                        HirAdContext.varRead(tapeVar, line),
                        HirAdContext.tupleCreate(frameElems, line),
                        line));
        fwd.add(
                new HirExpr.While(
                        fullCond,
                        HirAdContext.block(bodyFwd, List.of(), PrimitiveKind.NONE, line),
                        HirAdContext.meta(line, PrimitiveKind.NONE)));

        List<HirExpr> rewrittenBodyBwd = new ArrayList<>(bodyBwd.size());
        for (HirExpr st : bodyBwd) {
            rewrittenBodyBwd.add(replaceReadVars(st, restoreMap));
        }

        Set<Integer> changedCots = new HashSet<>();
        collectMutatedVarIds(bodyBwd, changedCots);
        changedCots.retainAll(cotVarIds);
        rev.add(() -> {
            w.forgetCots(changedCots);
            for (HirVar slot : restoreMap.values()) {
                w.activeBwdSink.add(
                        HirAdContext.def(slot, defaultInitValue(slot.primitiveKind(), line), line));
            }
            HirVar tIdx = w.ctx.freshVar(w.fnId, "$tIdx", PrimitiveKind.INT, true, w.declVars);
            w.activeBwdSink.add(
                    HirAdContext.def(
                            tIdx,
                            HirAdContext.intBin(
                                    HirExpr.BinaryOp.SUB,
                                    HirAdContext.listSize(
                                            HirAdContext.varRead(tapeVar, line), line),
                                    HirAdContext.constInt(1, line),
                                    line),
                            line));
            List<HirExpr> revLoop = new ArrayList<>();
            HirVar frame = w.ctx.freshVar(w.fnId, "$tFrm", PrimitiveKind.NONE, false, w.declVars);
            revLoop.add(
                    HirAdContext.def(
                            frame,
                            HirAdContext.listGet(
                                    HirAdContext.varRead(tapeVar, line),
                                    HirAdContext.varRead(tIdx, line),
                                    PrimitiveKind.NONE,
                                    line),
                            line));
            for (int i = 0; i < snapVars.size(); i++) {
                HirVar slot = restoreMap.get(snapVars.get(i).id());
                revLoop.add(
                        HirAdContext.assign(
                                slot,
                                HirAdContext.tupleGet(
                                        HirAdContext.varRead(frame, line),
                                        i,
                                        slot.primitiveKind(),
                                        line),
                                line));
            }
            revLoop.addAll(rewrittenBodyBwd);
            revLoop.add(
                    HirAdContext.assign(
                            tIdx,
                            HirAdContext.intBin(
                                    HirExpr.BinaryOp.SUB,
                                    HirAdContext.varRead(tIdx, line),
                                    HirAdContext.constInt(1, line),
                                    line),
                            line));
            w.activeBwdSink.add(
                    new HirExpr.While(
                            HirAdContext.intBin(
                                    HirExpr.BinaryOp.GTE,
                                    HirAdContext.varRead(tIdx, line),
                                    HirAdContext.constInt(0, line),
                                    line),
                            HirAdContext.block(revLoop, List.of(), PrimitiveKind.NONE, line),
                            HirAdContext.meta(line, PrimitiveKind.NONE)));
        });
        return HirAdContext.constNull(line);
    }

    static void hoistBranchCapturesAcrossPasses(
            HirAdVjpWorker w,
            List<HirExpr> fwdStmts,
            List<HirExpr> bwdStmts,
            List<HirExpr> prologueInits,
            int line) {
        Set<Integer> branchScopedInFwd = new HashSet<>();
        for (HirExpr st : fwdStmts) {
            collectBranchScopedVarIds(st, false, branchScopedInFwd);
        }
        if (branchScopedInFwd.isEmpty()) {
            return;
        }
        Set<Integer> excludedIds = new HashSet<>();
        for (HirVar cv : w.cotVars.values()) {
            excludedIds.add(cv.id());
        }
        collectDefinedVarIds(bwdStmts, excludedIds);
        LinkedHashSet<HirVar> readInBwd = new LinkedHashSet<>();
        for (HirExpr st : bwdStmts) {
            collectReadVars(st, branchScopedInFwd, excludedIds, readInBwd);
        }
        if (readInBwd.isEmpty()) {
            return;
        }
        Map<Integer, HirVar> bcapMap = new HashMap<>();
        for (HirVar sv : readInBwd) {
            HirVar cap =
                    w.ctx.freshVar(
                            w.fnId, "$bcap_" + sv.name(), sv.primitiveKind(), true, w.declVars);
            bcapMap.put(sv.id(), cap);
            prologueInits.add(
                    HirAdContext.def(cap, defaultInitValue(sv.primitiveKind(), line), line));
        }
        for (int i = 0; i < fwdStmts.size(); i++) {
            fwdStmts.set(i, instrumentBranchCaptures(fwdStmts.get(i), bcapMap));
        }
        for (int i = 0; i < bwdStmts.size(); i++) {
            bwdStmts.set(i, replaceReadVars(bwdStmts.get(i), bcapMap));
        }
    }

    static HirExpr defaultInitValue(PrimitiveKind pk, int line) {
        if (!pk.isPrimitive()) {
            return HirAdContext.constNull(line);
        }
        if (pk == PrimitiveKind.BOOL) {
            return HirAdContext.constBool(false, line);
        }
        if (HirAdScalarRules.isFloatKind(pk)) {
            return HirAdContext.constFloatScalar(0.0, pk, line);
        }
        return HirAdContext.coerceToKind(HirAdContext.constInt(0, line), pk, line);
    }

    private static void collectBranchScopedVarIds(
            HirExpr expr, boolean inBranch, Set<Integer> out) {
        if (expr == null) {
            return;
        }
        switch (expr) {
            case HirExpr.Def d -> {
                if (inBranch) {
                    out.add(d.var().id());
                }
                collectBranchScopedVarIds(d.value(), inBranch, out);
            }
            case HirExpr.If iff -> {
                collectBranchScopedVarIds(iff.cond(), inBranch, out);
                collectBranchScopedVarIds(iff.thenBranch(), true, out);
                collectBranchScopedVarIds(iff.elseBranch(), true, out);
            }
            case HirExpr.While wh -> {
                collectBranchScopedVarIds(wh.cond(), true, out);
                collectBranchScopedVarIds(wh.body(), true, out);
            }
            case HirExpr.Try tr -> {
                for (HirExpr s : tr.tryBody()) {
                    collectBranchScopedVarIds(s, true, out);
                }
                for (HirExpr.HirCatch c : tr.catches()) {
                    if (c.var() != null) {
                        out.add(c.var().id());
                    }
                    for (HirExpr s : c.body()) {
                        collectBranchScopedVarIds(s, true, out);
                    }
                }
                for (HirExpr s : tr.finallyBody()) {
                    collectBranchScopedVarIds(s, true, out);
                }
            }
            default -> expr.forEachChild(c -> collectBranchScopedVarIds(c, inBranch, out));
        }
    }

    /** Copies every variable of {@code captures} to its capture where it gets a value. */
    private static HirExpr instrumentBranchCaptures(HirExpr expr, Map<Integer, HirVar> captures) {
        if (expr == null) {
            return null;
        }
        if (expr instanceof HirExpr.Block b
                && !b.statements().isEmpty()
                && isRead(b.statements().getLast())) {
            return captureObjectsAtTheEnd(b, captures);
        }
        HirExpr e = expr.mapChildren(c -> instrumentBranchCaptures(c, captures));
        HirVar var =
                switch (e) {
                    case HirExpr.Def d -> d.var();
                    case HirExpr.VarAssign va -> va.var();
                    default -> null;
                };
        HirVar capture = var != null ? captures.get(var.id()) : null;
        if (capture == null) {
            return e;
        }
        int line = e.meta().line();
        return HirAdContext.block(
                List.of(
                        e,
                        HirAdContext.assign(capture, HirAdContext.varRead(var, line), line),
                        HirAdContext.varRead(var, line)),
                List.of(),
                e.meta().kind(),
                line);
    }

    /**
     * Captures the objects that {@code b} defines after it has filled them, such as the tape of a
     * loop. The reverse of this code, for a second derivative, then hands the cotangent of the
     * capture to the object before it reaches the code that filled it.
     */
    private static HirExpr captureObjectsAtTheEnd(HirExpr.Block b, Map<Integer, HirVar> captures) {
        List<HirExpr> stmts = new ArrayList<>();
        List<HirExpr> atEnd = new ArrayList<>();
        for (HirExpr st : b.statements()) {
            HirVar capture =
                    st instanceof HirExpr.Def d
                                    && !d.var().mutable()
                                    && !d.var().primitiveKind().isPrimitive()
                            ? captures.get(d.var().id())
                            : null;
            if (capture == null) {
                stmts.add(instrumentBranchCaptures(st, captures));
                continue;
            }
            int line = st.meta().line();
            HirVar var = ((HirExpr.Def) st).var();
            stmts.add(st.mapChildren(c -> instrumentBranchCaptures(c, captures)));
            atEnd.add(HirAdContext.assign(capture, HirAdContext.varRead(var, line), line));
        }
        stmts.addAll(stmts.size() - 1, atEnd);
        return new HirExpr.Block(
                stmts,
                b.opensNamespaceScope(),
                b.declaredNames(),
                b.declaredVars(),
                b.innerWideningRank(),
                b.meta());
    }

    private static boolean isRead(HirExpr e) {
        return e instanceof HirExpr.VarRead
                || e instanceof HirExpr.Const
                || (e instanceof HirExpr.Coerce c && isRead(c.operand()));
    }

    private static void collectDefinedVarIds(List<HirExpr> stmts, Set<Integer> out) {
        for (HirExpr s : stmts) {
            if (s != null) {
                if (s instanceof HirExpr.Def d) {
                    out.add(d.var().id());
                }
                s.forEachChild(c -> collectDefinedVarIds(Collections.singletonList(c), out));
            }
        }
    }

    private static void collectMutatedVarIds(List<HirExpr> stmts, Set<Integer> out) {
        for (HirExpr s : stmts) {
            if (s != null) {
                if (s instanceof HirExpr.VarAssign va) {
                    out.add(va.var().id());
                }
                s.forEachChild(c -> collectMutatedVarIds(Collections.singletonList(c), out));
            }
        }
    }

    private static void collectReadVars(
            HirExpr expr,
            Set<Integer> candidateIds,
            Set<Integer> cotIds,
            LinkedHashSet<HirVar> out) {
        if (expr != null) {
            if (expr instanceof HirExpr.VarRead vr
                    && candidateIds.contains(vr.var().id())
                    && !cotIds.contains(vr.var().id())) {
                out.add(vr.var());
            }
            expr.forEachChild(c -> collectReadVars(c, candidateIds, cotIds, out));
        }
    }

    private static HirExpr replaceReadVars(HirExpr expr, Map<Integer, HirVar> map) {
        if (expr == null) {
            return null;
        }
        if (expr instanceof HirExpr.VarRead vr && map.containsKey(vr.var().id())) {
            return new HirExpr.VarRead(map.get(vr.var().id()), vr.meta());
        }
        return expr.mapChildren(c -> replaceReadVars(c, map));
    }
}
