package org.babblelang.opt.hir;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.NominalRefTypes;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirIntrinsic;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.HirRewriter;

/**
 * Sub-pass 5 of {@link ScalarReplacePass}: scalar replacement of non-escaping local {@code slice of
 * T} variables ({@code BIP078-D2}, {@code BIP078-D5}).
 *
 * <p>Replaces local {@code def s = arr.slice(lo, hi)} / {@code arr.sliceLen(off, n)} / {@code
 * arr.asSlice()} variables whose only uses are {@code size}, {@code get}/{@code set}, byte-slice
 * LE/BE ops, and BLAS-1 ({@code dot}/{@code scale}/{@code axpy}) with three flat locals {@code
 * ($sl_base, $sl_off, $sl_len)}, preserving exact eager bounds validation and per-access bounds
 * checks so subsequent {@link HirSccpPass} / {@link HirLicmPass} / C2 eliminate checks inside
 * counted loops with zero {@code Slice} object allocation.
 */
final class SliceSroaHelper {
    private static final LoweringTargets.DefTarget LEXICAL_DEF =
            new LoweringTargets.DefTarget(LoweringTargets.DefKind.LEXICAL, -1);
    private static final String[] NO_NAMES = new String[0];

    private SliceSroaHelper() {}

    private static final Map<LoweringTargets.SliceOpKind, Integer> BYTE_OP_WIDTHS =
            initByteOpWidths();
    private static final Map<LoweringTargets.SliceOpKind, LoweringTargets.ArrayOpKind> TO_ARRAY_OP =
            initToArrayOp();

    private static Map<LoweringTargets.SliceOpKind, Integer> initByteOpWidths() {
        EnumMap<LoweringTargets.SliceOpKind, Integer> m =
                new EnumMap<>(LoweringTargets.SliceOpKind.class);
        for (LoweringTargets.SliceOpKind k :
                List.of(
                        LoweringTargets.SliceOpKind.GET_I16_LE,
                        LoweringTargets.SliceOpKind.GET_I16_BE,
                        LoweringTargets.SliceOpKind.GET_U16_LE,
                        LoweringTargets.SliceOpKind.GET_U16_BE,
                        LoweringTargets.SliceOpKind.SET_I16_LE,
                        LoweringTargets.SliceOpKind.SET_I16_BE)) {
            m.put(k, 2);
        }
        for (LoweringTargets.SliceOpKind k :
                List.of(
                        LoweringTargets.SliceOpKind.GET_I32_LE,
                        LoweringTargets.SliceOpKind.GET_I32_BE,
                        LoweringTargets.SliceOpKind.GET_F32_LE,
                        LoweringTargets.SliceOpKind.GET_F32_BE,
                        LoweringTargets.SliceOpKind.SET_I32_LE,
                        LoweringTargets.SliceOpKind.SET_I32_BE,
                        LoweringTargets.SliceOpKind.SET_F32_LE,
                        LoweringTargets.SliceOpKind.SET_F32_BE)) {
            m.put(k, 4);
        }
        for (LoweringTargets.SliceOpKind k :
                List.of(
                        LoweringTargets.SliceOpKind.GET_I64_LE,
                        LoweringTargets.SliceOpKind.GET_I64_BE,
                        LoweringTargets.SliceOpKind.GET_F64_LE,
                        LoweringTargets.SliceOpKind.GET_F64_BE,
                        LoweringTargets.SliceOpKind.SET_I64_LE,
                        LoweringTargets.SliceOpKind.SET_I64_BE,
                        LoweringTargets.SliceOpKind.SET_F64_LE,
                        LoweringTargets.SliceOpKind.SET_F64_BE)) {
            m.put(k, 8);
        }
        return m;
    }

    private static Map<LoweringTargets.SliceOpKind, LoweringTargets.ArrayOpKind> initToArrayOp() {
        EnumMap<LoweringTargets.SliceOpKind, LoweringTargets.ArrayOpKind> m =
                new EnumMap<>(LoweringTargets.SliceOpKind.class);
        m.put(LoweringTargets.SliceOpKind.GET, LoweringTargets.ArrayOpKind.GET);
        m.put(LoweringTargets.SliceOpKind.SET, LoweringTargets.ArrayOpKind.SET);
        m.put(LoweringTargets.SliceOpKind.GET_U8, LoweringTargets.ArrayOpKind.GET_U8);
        m.put(LoweringTargets.SliceOpKind.GET_I16_LE, LoweringTargets.ArrayOpKind.GET_I16_LE);
        m.put(LoweringTargets.SliceOpKind.GET_I16_BE, LoweringTargets.ArrayOpKind.GET_I16_BE);
        m.put(LoweringTargets.SliceOpKind.GET_U16_LE, LoweringTargets.ArrayOpKind.GET_U16_LE);
        m.put(LoweringTargets.SliceOpKind.GET_U16_BE, LoweringTargets.ArrayOpKind.GET_U16_BE);
        m.put(LoweringTargets.SliceOpKind.GET_I32_LE, LoweringTargets.ArrayOpKind.GET_I32_LE);
        m.put(LoweringTargets.SliceOpKind.GET_I32_BE, LoweringTargets.ArrayOpKind.GET_I32_BE);
        m.put(LoweringTargets.SliceOpKind.GET_I64_LE, LoweringTargets.ArrayOpKind.GET_I64_LE);
        m.put(LoweringTargets.SliceOpKind.GET_I64_BE, LoweringTargets.ArrayOpKind.GET_I64_BE);
        m.put(LoweringTargets.SliceOpKind.GET_F32_LE, LoweringTargets.ArrayOpKind.GET_F32_LE);
        m.put(LoweringTargets.SliceOpKind.GET_F32_BE, LoweringTargets.ArrayOpKind.GET_F32_BE);
        m.put(LoweringTargets.SliceOpKind.GET_F64_LE, LoweringTargets.ArrayOpKind.GET_F64_LE);
        m.put(LoweringTargets.SliceOpKind.GET_F64_BE, LoweringTargets.ArrayOpKind.GET_F64_BE);
        m.put(LoweringTargets.SliceOpKind.SET_I16_LE, LoweringTargets.ArrayOpKind.SET_I16_LE);
        m.put(LoweringTargets.SliceOpKind.SET_I16_BE, LoweringTargets.ArrayOpKind.SET_I16_BE);
        m.put(LoweringTargets.SliceOpKind.SET_I32_LE, LoweringTargets.ArrayOpKind.SET_I32_LE);
        m.put(LoweringTargets.SliceOpKind.SET_I32_BE, LoweringTargets.ArrayOpKind.SET_I32_BE);
        m.put(LoweringTargets.SliceOpKind.SET_I64_LE, LoweringTargets.ArrayOpKind.SET_I64_LE);
        m.put(LoweringTargets.SliceOpKind.SET_I64_BE, LoweringTargets.ArrayOpKind.SET_I64_BE);
        m.put(LoweringTargets.SliceOpKind.SET_F32_LE, LoweringTargets.ArrayOpKind.SET_F32_LE);
        m.put(LoweringTargets.SliceOpKind.SET_F32_BE, LoweringTargets.ArrayOpKind.SET_F32_BE);
        m.put(LoweringTargets.SliceOpKind.SET_F64_LE, LoweringTargets.ArrayOpKind.SET_F64_LE);
        m.put(LoweringTargets.SliceOpKind.SET_F64_BE, LoweringTargets.ArrayOpKind.SET_F64_BE);
        return m;
    }

    private record SliceCandidate(
            HirVar origVar,
            HirExpr.Intrinsic createIn,
            HirIntrinsic.SliceOp createOp,
            HirVar baseVar,
            HirVar offVar,
            HirVar lenVar) {}

    static HirModule scalarizeLocalSlices(HirModule module, int[] nextVarId, int[] rewrites) {
        boolean changed = false;
        Map<Integer, HirFunction> newFns = new LinkedHashMap<>();
        for (Map.Entry<Integer, HirFunction> e : module.functions().entrySet()) {
            HirFunction fn = e.getValue();
            if (!fn.namespaceScope()) {
                HirFunction updated = scalarizeInFunction(fn, nextVarId, rewrites);
                if (updated != fn) {
                    changed = true;
                    fn = updated;
                }
            }
            newFns.put(e.getKey(), fn);
        }
        if (!changed) {
            return module;
        }
        return module.withUpdates(
                module.topLevelStatements(),
                newFns,
                module.classes(),
                module.interfaces(),
                nextVarId[0],
                module.nextOwnerId());
    }

    private static HirFunction scalarizeInFunction(
            HirFunction fn, int[] nextVarId, int[] rewrites) {
        HirFunction cur = fn;
        for (int round = 0; round < 2; round++) {
            HirFunction next = scalarizeRound(cur, nextVarId, rewrites);
            if (next == cur) {
                break;
            }
            cur = next;
        }
        return cur;
    }

    private static HirFunction scalarizeRound(HirFunction fn, int[] nextVarId, int[] rewrites) {
        Map<Integer, HirVar> localVars = new LinkedHashMap<>();
        collectEligibleLocalVars(fn, localVars);

        Map<Integer, HirExpr.Def> defByVar = new LinkedHashMap<>();
        Set<Integer> disqualified = new HashSet<>();
        if (!localVars.isEmpty()) {
            for (HirExpr stmt : fn.body()) {
                collectDefs(stmt, localVars, defByVar, disqualified);
            }
        }
        Set<Integer> candidates = new HashSet<>(defByVar.keySet());
        candidates.removeAll(disqualified);

        // Fixed-point escape pruning: DOT / AXPY require BOTH slice operands to remain scalarized
        // (either a scalarized local var or an inline OF_ARRAY/OF_RANGE/OF_LEN slice create).
        boolean pruned = true;
        while (pruned && !candidates.isEmpty()) {
            pruned = false;
            Set<Integer> bad = new HashSet<>();
            verifyStmts(fn.body(), true, candidates, bad);
            if (!bad.isEmpty()) {
                candidates.removeAll(bad);
                pruned = true;
            }
        }
        if (candidates.isEmpty() && !hasInlineBlas1(fn.body())) {
            return fn;
        }

        Map<Integer, SliceCandidate> plan = new HashMap<>();
        for (int varId : candidates) {
            HirExpr.Def def = defByVar.get(varId);
            HirExpr.Intrinsic createIn =
                    (HirExpr.Intrinsic) RecordLayout.unwrapOwnership(def.value());
            HirIntrinsic.SliceOp createOp = (HirIntrinsic.SliceOp) createIn.op();
            HirVar v = def.var();
            String arrRefDesc = arrayRefInternalName(createOp.elemKind(), createOp.arrayClass());
            HirVar baseVar =
                    synthVar(
                            nextVarId, v.name() + "$base", fn.id(), PrimitiveKind.NONE, arrRefDesc);
            HirVar offVar =
                    synthVar(nextVarId, v.name() + "$off", fn.id(), PrimitiveKind.INT, null);
            HirVar lenVar =
                    synthVar(nextVarId, v.name() + "$len", fn.id(), PrimitiveKind.INT, null);
            plan.put(varId, new SliceCandidate(v, createIn, createOp, baseVar, offVar, lenVar));
        }

        int[] localRewrites = {0};
        List<HirVar> newDecls = expandDeclaredVars(fn.declaredVars(), plan);
        List<HirExpr> newBody = rewriteStmts(fn.body(), fn.id(), plan, nextVarId, localRewrites);
        if (localRewrites[0] == 0) {
            return fn;
        }
        rewrites[0] += localRewrites[0];
        return fn.withBodyAndDeclaredVars(newBody, newDecls);
    }

    private static HirVar synthVar(
            int[] nextVarId, String name, int ownerFnId, PrimitiveKind kind, String refInternal) {
        return new HirVar(
                nextVarId[0]++,
                "$sl_" + name,
                VariableKind.DEFINITION,
                ownerFnId,
                kind,
                false,
                true,
                false,
                true,
                true,
                false,
                refInternal);
    }

    private static void collectEligibleLocalVars(HirFunction fn, Map<Integer, HirVar> out) {
        Set<Integer> paramIds = new HashSet<>();
        for (HirParam p : fn.params()) {
            if (p.var() != null) {
                paramIds.add(p.var().id());
            }
        }
        addEligibleVars(fn.declaredVars(), paramIds, out);
        for (HirExpr s : fn.body()) {
            collectBlockVars(s, out);
        }
    }

    private static void collectBlockVars(HirExpr expr, Map<Integer, HirVar> out) {
        if (expr == null) {
            return;
        }
        if (expr instanceof HirExpr.Block b) {
            addEligibleVars(b.declaredVars(), null, out);
        } else if (expr instanceof HirExpr.For f) {
            addEligibleVars(f.bodyDeclaredVars(), null, out);
        } else if (expr instanceof HirExpr.Try t) {
            addEligibleVars(t.tryDeclaredVars(), null, out);
            for (HirExpr.HirCatch cc : t.catches()) {
                addEligibleVars(cc.declaredVars(), null, out);
            }
            addEligibleVars(t.finallyDeclaredVars(), null, out);
        }
        expr.forEachChild(c -> collectBlockVars(c, out));
    }

    private static void addEligibleVars(
            List<HirVar> vars, Set<Integer> exclude, Map<Integer, HirVar> out) {
        for (HirVar v : vars) {
            if (v != null
                    && !v.cell()
                    && !v.isCaptured()
                    && v.kind() == VariableKind.DEFINITION
                    && (exclude == null || !exclude.contains(v.id()))) {
                out.put(v.id(), v);
            }
        }
    }

    private static List<HirVar> expandDeclaredVars(
            List<HirVar> vars, Map<Integer, SliceCandidate> plan) {
        List<HirVar> out = null;
        for (int i = 0; i < vars.size(); i++) {
            HirVar v = vars.get(i);
            SliceCandidate cand = plan.get(v.id());
            if (cand != null) {
                if (out == null) {
                    out = new ArrayList<>(vars.subList(0, i));
                }
                out.add(cand.baseVar());
                out.add(cand.offVar());
                out.add(cand.lenVar());
            } else if (out != null) {
                out.add(v);
            }
        }
        return out != null ? out : vars;
    }

    private static String arrayRefInternalName(PrimitiveKind ek, Class<?> arrCls) {
        if (ek != null && ek.isPrimitive() && !ek.isHalfFloat()) {
            return "[" + NominalRefTypes.primitiveDesc(ek);
        }
        if (arrCls != null && arrCls.isArray()) {
            return arrCls.getName().replace('.', '/');
        }
        return "[Ljava/lang/Object;";
    }

    private static void collectDefs(
            HirExpr expr,
            Map<Integer, HirVar> localVars,
            Map<Integer, HirExpr.Def> defByVar,
            Set<Integer> disqualified) {
        if (expr == null) {
            return;
        }
        if (expr instanceof HirExpr.Def d
                && d.var() != null
                && localVars.containsKey(d.var().id())) {
            int vid = d.var().id();
            HirExpr unwrapped = d.value() != null ? RecordLayout.unwrapOwnership(d.value()) : null;
            if (d.meta().checkedType() == null
                    && unwrapped instanceof HirExpr.Intrinsic sIn
                    && sIn.op() instanceof HirIntrinsic.SliceOp sop
                    && isScalarizableCreate(sop.kind())) {
                if (defByVar.containsKey(vid)) {
                    disqualified.add(vid);
                } else {
                    defByVar.put(vid, d);
                }
            } else {
                disqualified.add(vid);
            }
        } else if (expr instanceof HirExpr.VarAssign a && localVars.containsKey(a.var().id())) {
            disqualified.add(a.var().id());
        }
        expr.forEachChild(child -> collectDefs(child, localVars, defByVar, disqualified));
    }

    private static boolean isScalarizableCreate(LoweringTargets.SliceOpKind k) {
        return k == LoweringTargets.SliceOpKind.OF_ARRAY
                || k == LoweringTargets.SliceOpKind.OF_RANGE
                || k == LoweringTargets.SliceOpKind.OF_LEN;
    }

    private static void verifyStmts(
            List<HirExpr> stmts, boolean lastValueUsed, Set<Integer> candidates, Set<Integer> bad) {
        for (int i = 0; i < stmts.size(); i++) {
            boolean used = lastValueUsed && (i == stmts.size() - 1);
            verifyExpr(stmts.get(i), used, candidates, bad);
        }
    }

    private static void verifyExpr(
            HirExpr expr, boolean valueUsed, Set<Integer> candidates, Set<Integer> bad) {
        if (expr == null) {
            return;
        }
        if (expr instanceof HirExpr.Def d && d.var() != null && candidates.contains(d.var().id())) {
            if (valueUsed) {
                bad.add(d.var().id());
            }
            HirExpr unwrapped = RecordLayout.unwrapOwnership(d.value());
            if (unwrapped instanceof HirExpr.Intrinsic sIn
                    && sIn.op() instanceof HirIntrinsic.SliceOp) {
                verifyExpr(sIn.receiver(), true, candidates, bad);
                for (HirExpr a : sIn.args()) {
                    verifyExpr(a, true, candidates, bad);
                }
            } else {
                bad.add(d.var().id());
                verifyExpr(d.value(), true, candidates, bad);
            }
            return;
        }
        if (expr instanceof HirExpr.VarRead vr && candidates.contains(vr.var().id())) {
            bad.add(vr.var().id());
            return;
        }
        if (expr instanceof HirExpr.Block b) {
            verifyStmts(b.statements(), valueUsed, candidates, bad);
            return;
        }
        if (expr instanceof HirExpr.If i) {
            verifyExpr(i.cond(), true, candidates, bad);
            verifyExpr(i.thenBranch(), valueUsed, candidates, bad);
            if (i.elseBranch() != null) {
                verifyExpr(i.elseBranch(), valueUsed, candidates, bad);
            }
            return;
        }
        if (expr instanceof HirExpr.While w) {
            verifyExpr(w.cond(), true, candidates, bad);
            verifyExpr(w.body(), false, candidates, bad);
            return;
        }
        if (expr instanceof HirExpr.For f) {
            if (f.countedRange() != null) {
                verifyExpr(f.countedRange().start(), true, candidates, bad);
                verifyExpr(f.countedRange().end(), true, candidates, bad);
                verifyExpr(f.countedRange().step(), true, candidates, bad);
            } else {
                verifyExpr(f.iterable(), true, candidates, bad);
            }
            verifyStmts(f.body(), false, candidates, bad);
            return;
        }
        if (expr instanceof HirExpr.Intrinsic in && in.op() instanceof HirIntrinsic.SliceOp op) {
            int recvId = sliceVarId(in.receiver(), candidates);
            HirExpr.Intrinsic inlineRecv = recvId < 0 ? inlineCreate(in.receiver()) : null;
            if (recvId >= 0 || inlineRecv != null) {
                switch (op.kind()) {
                    case DOT -> {
                        HirExpr otherExpr = in.args().get(0);
                        int otherId = sliceVarId(otherExpr, candidates);
                        HirExpr.Intrinsic inlineOther =
                                otherId < 0 ? inlineCreate(otherExpr) : null;
                        if (otherId >= 0 || inlineOther != null) {
                            if (inlineRecv != null) {
                                verifyInlineCreate(inlineRecv, candidates, bad);
                            }
                            if (inlineOther != null) {
                                verifyInlineCreate(inlineOther, candidates, bad);
                            }
                            return;
                        }
                        if (recvId >= 0) {
                            bad.add(recvId);
                        } else {
                            verifyInlineCreate(inlineRecv, candidates, bad);
                        }
                        verifyExpr(otherExpr, true, candidates, bad);
                        return;
                    }
                    case AXPY -> {
                        verifyExpr(in.args().get(0), true, candidates, bad);
                        HirExpr otherExpr = in.args().get(1);
                        int otherId = sliceVarId(otherExpr, candidates);
                        HirExpr.Intrinsic inlineOther =
                                otherId < 0 ? inlineCreate(otherExpr) : null;
                        if (otherId >= 0 || inlineOther != null) {
                            if (inlineRecv != null) {
                                verifyInlineCreate(inlineRecv, candidates, bad);
                            }
                            if (inlineOther != null) {
                                verifyInlineCreate(inlineOther, candidates, bad);
                            }
                            return;
                        }
                        if (recvId >= 0) {
                            bad.add(recvId);
                        } else {
                            verifyInlineCreate(inlineRecv, candidates, bad);
                        }
                        verifyExpr(otherExpr, true, candidates, bad);
                        return;
                    }
                    case SCALE -> {
                        if (inlineRecv != null) {
                            verifyInlineCreate(inlineRecv, candidates, bad);
                        }
                        for (HirExpr a : in.args()) {
                            verifyExpr(a, true, candidates, bad);
                        }
                        return;
                    }
                    case COPY_TO -> {
                        if (in.args().size() == 4) {
                            if (inlineRecv != null) {
                                verifyInlineCreate(inlineRecv, candidates, bad);
                            }
                            HirExpr dstExpr = in.args().get(0);
                            int dstId = sliceVarId(dstExpr, candidates);
                            HirExpr.Intrinsic inlineDst = dstId < 0 ? inlineCreate(dstExpr) : null;
                            if (inlineDst != null) {
                                verifyInlineCreate(inlineDst, candidates, bad);
                            } else if (dstId < 0) {
                                verifyExpr(dstExpr, true, candidates, bad);
                            }
                            for (int i = 1; i < 4; i++) {
                                verifyExpr(in.args().get(i), true, candidates, bad);
                            }
                            return;
                        }
                        if (recvId >= 0) {
                            bad.add(recvId);
                        } else {
                            verifyInlineCreate(inlineRecv, candidates, bad);
                        }
                        for (HirExpr a : in.args()) {
                            verifyExpr(a, true, candidates, bad);
                        }
                        return;
                    }
                    default -> {
                        if (recvId >= 0) {
                            switch (op.kind()) {
                                case SIZE,
                                        GET,
                                        SET,
                                        GET_U8,
                                        GET_I16_LE,
                                        GET_I16_BE,
                                        GET_U16_LE,
                                        GET_U16_BE,
                                        GET_I32_LE,
                                        GET_I32_BE,
                                        GET_I64_LE,
                                        GET_I64_BE,
                                        GET_F32_LE,
                                        GET_F32_BE,
                                        GET_F64_LE,
                                        GET_F64_BE,
                                        SET_I16_LE,
                                        SET_I16_BE,
                                        SET_I32_LE,
                                        SET_I32_BE,
                                        SET_I64_LE,
                                        SET_I64_BE,
                                        SET_F32_LE,
                                        SET_F32_BE,
                                        SET_F64_LE,
                                        SET_F64_BE -> {
                                    for (HirExpr a : in.args()) {
                                        verifyExpr(a, true, candidates, bad);
                                    }
                                    return;
                                }
                                default -> {
                                    bad.add(recvId);
                                    for (HirExpr a : in.args()) {
                                        verifyExpr(a, true, candidates, bad);
                                    }
                                    return;
                                }
                            }
                        }
                    }
                }
            }
        }
        expr.forEachChild(child -> verifyExpr(child, true, candidates, bad));
    }

    private static int sliceVarId(HirExpr expr, Set<Integer> candidates) {
        if (expr instanceof HirExpr.VarRead vr && candidates.contains(vr.var().id())) {
            return vr.var().id();
        }
        return -1;
    }

    private static List<HirExpr> rewriteStmts(
            List<HirExpr> stmts,
            int fnId,
            Map<Integer, SliceCandidate> plan,
            int[] nextVarId,
            int[] rewrites) {
        List<HirExpr> out = null;
        for (int i = 0; i < stmts.size(); i++) {
            HirExpr s = stmts.get(i);
            HirExpr ns = rewriteExpr(s, fnId, plan, nextVarId, rewrites);
            if (ns != s && out == null) {
                out = new ArrayList<>(stmts.subList(0, i));
            }
            if (out != null) {
                out.add(ns);
            }
        }
        return out != null ? out : stmts;
    }

    private static HirExpr rewriteExpr(
            HirExpr expr,
            int fnId,
            Map<Integer, SliceCandidate> plan,
            int[] nextVarId,
            int[] rewrites) {
        if (expr == null) {
            return null;
        }
        if (expr instanceof HirExpr.Block blk) {
            List<HirVar> newDecls = expandDeclaredVars(blk.declaredVars(), plan);
            List<HirExpr> newStmts =
                    rewriteStmts(blk.statements(), fnId, plan, nextVarId, rewrites);
            if (newDecls == blk.declaredVars() && newStmts == blk.statements()) {
                return blk;
            }
            return new HirExpr.Block(
                    newStmts,
                    blk.opensNamespaceScope(),
                    blk.declaredNames(),
                    newDecls,
                    blk.innerWideningRank(),
                    blk.meta());
        }
        if (expr instanceof HirExpr.For f) {
            List<HirVar> newDecls = expandDeclaredVars(f.bodyDeclaredVars(), plan);
            HirExpr newIter = rewriteExpr(f.iterable(), fnId, plan, nextVarId, rewrites);
            HirExpr.CountedRangeLoop cr = f.countedRange();
            HirExpr.CountedRangeLoop newCr = cr;
            if (cr != null) {
                HirExpr ns = rewriteExpr(cr.start(), fnId, plan, nextVarId, rewrites);
                HirExpr ne = rewriteExpr(cr.end(), fnId, plan, nextVarId, rewrites);
                HirExpr nst = rewriteExpr(cr.step(), fnId, plan, nextVarId, rewrites);
                if (ns != cr.start() || ne != cr.end() || nst != cr.step()) {
                    newCr =
                            new HirExpr.CountedRangeLoop(
                                    ns, ne, nst, cr.inclusive(), cr.descending(), cr.elemKind());
                }
            }
            List<HirExpr> newBody = rewriteStmts(f.body(), fnId, plan, nextVarId, rewrites);
            if (newDecls == f.bodyDeclaredVars()
                    && newIter == f.iterable()
                    && newCr == cr
                    && newBody == f.body()) {
                return f;
            }
            return new HirExpr.For(
                    newIter,
                    f.target(),
                    f.loopVar(),
                    newDecls,
                    newBody,
                    f.bodyWideningRank(),
                    f.elemSamTarget(),
                    newCr,
                    f.meta());
        }
        if (expr instanceof HirExpr.Def d && d.var() != null && plan.containsKey(d.var().id())) {
            return buildScalarizedDef(plan.get(d.var().id()), d, fnId, plan, nextVarId, rewrites);
        }
        if (expr instanceof HirExpr.Intrinsic in && in.op() instanceof HirIntrinsic.SliceOp op) {
            if (op.kind() == LoweringTargets.SliceOpKind.SCALE
                    || op.kind() == LoweringTargets.SliceOpKind.DOT
                    || op.kind() == LoweringTargets.SliceOpKind.AXPY) {
                HirExpr rewritten = tryRewriteBlas1(in, op, fnId, plan, nextVarId, rewrites);
                if (rewritten != null) {
                    return rewritten;
                }
            }
            if (op.kind() == LoweringTargets.SliceOpKind.COPY_TO && in.args().size() == 4) {
                HirExpr rewritten = tryRewriteCopyTo(in, op, fnId, plan, nextVarId, rewrites);
                if (rewritten != null) {
                    return rewritten;
                }
            }
            if (in.receiver() instanceof HirExpr.VarRead vr) {
                SliceCandidate cand = plan.get(vr.var().id());
                if (cand != null) {
                    return rewriteSliceOp(in, op, cand, fnId, plan, nextVarId, rewrites);
                }
            }
        }
        return HirRewriter.rewriteChildren(
                expr, child -> rewriteExpr(child, fnId, plan, nextVarId, rewrites));
    }

    private static HirExpr.Intrinsic inlineCreate(HirExpr expr) {
        if (expr == null) {
            return null;
        }
        HirExpr u = RecordLayout.unwrapOwnership(expr);
        return (u instanceof HirExpr.Intrinsic in
                        && in.op() instanceof HirIntrinsic.SliceOp sop
                        && isScalarizableCreate(sop.kind()))
                ? in
                : null;
    }

    private static void verifyInlineCreate(
            HirExpr.Intrinsic create, Set<Integer> candidates, Set<Integer> bad) {
        verifyExpr(create.receiver(), true, candidates, bad);
        for (HirExpr a : create.args()) {
            verifyExpr(a, true, candidates, bad);
        }
    }

    private static boolean hasInlineBlas1(List<HirExpr> stmts) {
        boolean[] found = {false};
        for (HirExpr s : stmts) {
            scanInlineBlas1(s, found);
            if (found[0]) {
                return true;
            }
        }
        return false;
    }

    private static void scanInlineBlas1(HirExpr expr, boolean[] found) {
        if (expr == null || found[0]) {
            return;
        }
        if (expr instanceof HirExpr.Intrinsic in && in.op() instanceof HirIntrinsic.SliceOp op) {
            if (op.kind() == LoweringTargets.SliceOpKind.SCALE
                    && inlineCreate(in.receiver()) != null) {
                found[0] = true;
                return;
            }
            if (op.kind() == LoweringTargets.SliceOpKind.DOT
                    && inlineCreate(in.receiver()) != null
                    && inlineCreate(in.args().get(0)) != null) {
                found[0] = true;
                return;
            }
            if (op.kind() == LoweringTargets.SliceOpKind.AXPY
                    && inlineCreate(in.receiver()) != null
                    && inlineCreate(in.args().get(1)) != null) {
                found[0] = true;
                return;
            }
            if (op.kind() == LoweringTargets.SliceOpKind.COPY_TO
                    && in.args().size() == 4
                    && inlineCreate(in.receiver()) != null) {
                found[0] = true;
                return;
            }
        }
        expr.forEachChild(c -> scanInlineBlas1(c, found));
    }

    private static HirExpr tryRewriteCopyTo(
            HirExpr.Intrinsic in,
            HirIntrinsic.SliceOp op,
            int fnId,
            Map<Integer, SliceCandidate> plan,
            int[] nextVarId,
            int[] rewrites) {
        SliceCandidate srcCand =
                in.receiver() instanceof HirExpr.VarRead vr ? plan.get(vr.var().id()) : null;
        HirExpr.Intrinsic srcInline = srcCand == null ? inlineCreate(in.receiver()) : null;
        if (srcCand == null && srcInline == null) {
            return null;
        }
        rewrites[0]++;
        int line = in.meta().line();
        ExprMeta refMeta = ExprMeta.of(line, PrimitiveKind.NONE).withNonNull(true);
        ExprMeta intMeta = ExprMeta.of(line, PrimitiveKind.INT);
        ExprMeta boolMeta = ExprMeta.of(line, PrimitiveKind.BOOL);
        List<HirExpr> stmts = new ArrayList<>();
        List<HirVar> temps = new ArrayList<>();

        SliceCandidate sUse =
                srcCand != null
                        ? srcCand
                        : bindInlineSlice(
                                srcInline, "cpSrc", line, fnId, plan, nextVarId, rewrites, stmts,
                                temps);
        HirExpr dstExpr = in.args().get(0);
        SliceCandidate dstCand =
                dstExpr instanceof HirExpr.VarRead dvr ? plan.get(dvr.var().id()) : null;
        HirExpr.Intrinsic dstInline = dstCand == null ? inlineCreate(dstExpr) : null;
        SliceCandidate dUse =
                dstCand != null
                        ? dstCand
                        : (dstInline != null
                                ? bindInlineSlice(
                                        dstInline, "cpDst", line, fnId, plan, nextVarId, rewrites,
                                        stmts, temps)
                                : null);
        HirExpr dstRewritten =
                dUse == null ? rewriteExpr(dstExpr, fnId, plan, nextVarId, rewrites) : null;
        HirVar dstVar = null;
        if (dUse == null) {
            dstVar = synthVar(nextVarId, "cpDstRef", fnId, PrimitiveKind.NONE, null);
            temps.add(dstVar);
            stmts.add(new HirExpr.Def(dstVar.name(), LEXICAL_DEF, dstVar, dstRewritten, refMeta));
        }

        HirVar dstOffVar = synthVar(nextVarId, "cpDstOff", fnId, PrimitiveKind.INT, null);
        HirVar srcOffVar = synthVar(nextVarId, "cpSrcOff", fnId, PrimitiveKind.INT, null);
        HirVar lenVar = synthVar(nextVarId, "cpLen", fnId, PrimitiveKind.INT, null);
        temps.add(dstOffVar);
        temps.add(srcOffVar);
        temps.add(lenVar);
        stmts.add(
                new HirExpr.Def(
                        dstOffVar.name(),
                        LEXICAL_DEF,
                        dstOffVar,
                        rewriteExpr(in.args().get(1), fnId, plan, nextVarId, rewrites),
                        intMeta));
        stmts.add(
                new HirExpr.Def(
                        srcOffVar.name(),
                        LEXICAL_DEF,
                        srcOffVar,
                        rewriteExpr(in.args().get(2), fnId, plan, nextVarId, rewrites),
                        intMeta));
        stmts.add(
                new HirExpr.Def(
                        lenVar.name(),
                        LEXICAL_DEF,
                        lenVar,
                        rewriteExpr(in.args().get(3), fnId, plan, nextVarId, rewrites),
                        intMeta));

        HirExpr rSrcBase = new HirExpr.VarRead(sUse.baseVar(), refMeta);
        HirExpr rSrcBaseOff = new HirExpr.VarRead(sUse.offVar(), intMeta);
        HirExpr rSrcLen = new HirExpr.VarRead(sUse.lenVar(), intMeta);
        HirExpr rDstOff = new HirExpr.VarRead(dstOffVar, intMeta);
        HirExpr rSrcOff = new HirExpr.VarRead(srcOffVar, intMeta);
        HirExpr rLen = new HirExpr.VarRead(lenVar, intMeta);
        HirExpr zero = new HirExpr.Const(0, intMeta);
        HirExpr srcRem =
                new HirExpr.Binary(HirExpr.BinaryOp.SUB, rSrcLen, rLen, "len", "cpLen", intMeta);
        HirExpr srcOob =
                or(
                        or(lt(rSrcOff, zero, boolMeta), lt(rLen, zero, boolMeta), boolMeta),
                        gt(rSrcOff, srcRem, boolMeta),
                        boolMeta);
        stmts.add(oobGuard(srcOob, op, rSrcBase, line));
        HirExpr absSrcOff =
                new HirExpr.Binary(
                        HirExpr.BinaryOp.ADD, rSrcBaseOff, rSrcOff, "off", "srcOff", intMeta);

        if (dUse != null) {
            HirExpr rDstBase = new HirExpr.VarRead(dUse.baseVar(), refMeta);
            HirExpr rDstBaseOff = new HirExpr.VarRead(dUse.offVar(), intMeta);
            HirExpr rDstLen = new HirExpr.VarRead(dUse.lenVar(), intMeta);
            HirExpr dstRem =
                    new HirExpr.Binary(
                            HirExpr.BinaryOp.SUB, rDstLen, rLen, "dlen", "cpLen", intMeta);
            HirExpr dstOob =
                    or(lt(rDstOff, zero, boolMeta), gt(rDstOff, dstRem, boolMeta), boolMeta);
            stmts.add(oobGuard(dstOob, op, rDstBase, line));
            HirExpr absDstOff =
                    new HirExpr.Binary(
                            HirExpr.BinaryOp.ADD, rDstBaseOff, rDstOff, "doff", "dstOff", intMeta);
            stmts.add(
                    HirExpr.Intrinsic.arrayOp(
                            LoweringTargets.ArrayOpKind.COPY_TO,
                            rSrcBase,
                            op.receiverText(),
                            op.elemKind(),
                            op.elementType(),
                            op.arrayClass(),
                            op.componentClass(),
                            List.of(rDstBase, absDstOff, absSrcOff, rLen),
                            in.meta()));
        } else {
            stmts.add(
                    HirExpr.Intrinsic.sliceOp(
                            LoweringTargets.SliceOpKind.COPY_FROM_ARRAY,
                            rSrcBase,
                            op.receiverText(),
                            op.elemKind(),
                            op.elementType(),
                            op.arrayClass(),
                            op.componentClass(),
                            List.of(new HirExpr.VarRead(dstVar, refMeta), rDstOff, absSrcOff, rLen),
                            in.meta()));
        }
        return new HirExpr.Block(stmts, false, NO_NAMES, temps, -1, in.meta());
    }

    private static HirExpr tryRewriteBlas1(
            HirExpr.Intrinsic in,
            HirIntrinsic.SliceOp op,
            int fnId,
            Map<Integer, SliceCandidate> plan,
            int[] nextVarId,
            int[] rewrites) {
        SliceCandidate recvCand =
                in.receiver() instanceof HirExpr.VarRead vr ? plan.get(vr.var().id()) : null;
        HirExpr.Intrinsic recvInline = recvCand == null ? inlineCreate(in.receiver()) : null;
        if (recvCand == null && recvInline == null) {
            return null;
        }
        int line = in.meta().line();
        ExprMeta refMeta = ExprMeta.of(line, PrimitiveKind.NONE).withNonNull(true);
        ExprMeta intMeta = ExprMeta.of(line, PrimitiveKind.INT);

        if (op.kind() == LoweringTargets.SliceOpKind.SCALE) {
            rewrites[0]++;
            if (recvCand != null) {
                HirExpr alpha = rewriteExpr(in.args().get(0), fnId, plan, nextVarId, rewrites);
                return HirExpr.Intrinsic.sliceOp(
                        LoweringTargets.SliceOpKind.SCALE_RAW,
                        new HirExpr.VarRead(recvCand.baseVar(), refMeta),
                        op.receiverText(),
                        op.elemKind(),
                        op.elementType(),
                        op.arrayClass(),
                        op.componentClass(),
                        List.of(
                                new HirExpr.VarRead(recvCand.offVar(), intMeta),
                                new HirExpr.VarRead(recvCand.lenVar(), intMeta),
                                alpha),
                        in.meta());
            }
            List<HirExpr> stmts = new ArrayList<>();
            List<HirVar> temps = new ArrayList<>();
            SliceCandidate rTmp =
                    bindInlineSlice(
                            recvInline, "r", line, fnId, plan, nextVarId, rewrites, stmts, temps);
            HirExpr alpha = rewriteExpr(in.args().get(0), fnId, plan, nextVarId, rewrites);
            stmts.add(
                    HirExpr.Intrinsic.sliceOp(
                            LoweringTargets.SliceOpKind.SCALE_RAW,
                            new HirExpr.VarRead(rTmp.baseVar(), refMeta),
                            op.receiverText(),
                            op.elemKind(),
                            op.elementType(),
                            op.arrayClass(),
                            op.componentClass(),
                            List.of(
                                    new HirExpr.VarRead(rTmp.offVar(), intMeta),
                                    new HirExpr.VarRead(rTmp.lenVar(), intMeta),
                                    alpha),
                            in.meta()));
            return new HirExpr.Block(stmts, false, NO_NAMES, temps, -1, in.meta());
        }

        int otherArgIdx = op.kind() == LoweringTargets.SliceOpKind.DOT ? 0 : 1;
        HirExpr otherExpr = in.args().get(otherArgIdx);
        SliceCandidate otherCand =
                otherExpr instanceof HirExpr.VarRead ovr ? plan.get(ovr.var().id()) : null;
        HirExpr.Intrinsic otherInline = otherCand == null ? inlineCreate(otherExpr) : null;
        if (otherCand == null && otherInline == null) {
            return null;
        }
        rewrites[0]++;
        List<HirExpr> stmts = new ArrayList<>();
        List<HirVar> temps = new ArrayList<>();
        SliceCandidate rUse =
                recvCand != null
                        ? recvCand
                        : bindInlineSlice(
                                recvInline,
                                "r",
                                line,
                                fnId,
                                plan,
                                nextVarId,
                                rewrites,
                                stmts,
                                temps);
        HirExpr alphaUse = null;
        if (op.kind() == LoweringTargets.SliceOpKind.AXPY) {
            HirExpr alphaRewritten = rewriteExpr(in.args().get(0), fnId, plan, nextVarId, rewrites);
            if (otherInline != null
                    && !(alphaRewritten instanceof HirExpr.VarRead
                            || alphaRewritten instanceof HirExpr.Const)) {
                PrimitiveKind ak =
                        op.elemKind() == PrimitiveKind.DOUBLE
                                ? PrimitiveKind.DOUBLE
                                : PrimitiveKind.FLOAT;
                HirVar alphaVar = synthVar(nextVarId, "alpha", fnId, ak, null);
                temps.add(alphaVar);
                ExprMeta aMeta = ExprMeta.of(line, ak);
                stmts.add(
                        new HirExpr.Def(
                                alphaVar.name(), LEXICAL_DEF, alphaVar, alphaRewritten, aMeta));
                alphaUse = new HirExpr.VarRead(alphaVar, aMeta);
            } else {
                alphaUse = alphaRewritten;
            }
        }
        SliceCandidate oUse =
                otherCand != null
                        ? otherCand
                        : bindInlineSlice(
                                otherInline,
                                "o",
                                line,
                                fnId,
                                plan,
                                nextVarId,
                                rewrites,
                                stmts,
                                temps);
        HirExpr rawOp =
                op.kind() == LoweringTargets.SliceOpKind.DOT
                        ? HirExpr.Intrinsic.sliceOp(
                                LoweringTargets.SliceOpKind.DOT_RAW,
                                new HirExpr.VarRead(rUse.baseVar(), refMeta),
                                op.receiverText(),
                                op.elemKind(),
                                op.elementType(),
                                op.arrayClass(),
                                op.componentClass(),
                                List.of(
                                        new HirExpr.VarRead(rUse.offVar(), intMeta),
                                        new HirExpr.VarRead(rUse.lenVar(), intMeta),
                                        new HirExpr.VarRead(oUse.baseVar(), refMeta),
                                        new HirExpr.VarRead(oUse.offVar(), intMeta),
                                        new HirExpr.VarRead(oUse.lenVar(), intMeta)),
                                in.meta())
                        : HirExpr.Intrinsic.sliceOp(
                                LoweringTargets.SliceOpKind.AXPY_RAW,
                                new HirExpr.VarRead(rUse.baseVar(), refMeta),
                                op.receiverText(),
                                op.elemKind(),
                                op.elementType(),
                                op.arrayClass(),
                                op.componentClass(),
                                List.of(
                                        new HirExpr.VarRead(rUse.offVar(), intMeta),
                                        new HirExpr.VarRead(rUse.lenVar(), intMeta),
                                        alphaUse,
                                        new HirExpr.VarRead(oUse.baseVar(), refMeta),
                                        new HirExpr.VarRead(oUse.offVar(), intMeta),
                                        new HirExpr.VarRead(oUse.lenVar(), intMeta)),
                                in.meta());
        if (stmts.isEmpty()) {
            return rawOp;
        }
        stmts.add(rawOp);
        return new HirExpr.Block(stmts, false, NO_NAMES, temps, -1, in.meta());
    }

    private static SliceCandidate bindInlineSlice(
            HirExpr.Intrinsic createIn,
            String tag,
            int line,
            int fnId,
            Map<Integer, SliceCandidate> plan,
            int[] nextVarId,
            int[] rewrites,
            List<HirExpr> stmts,
            List<HirVar> temps) {
        HirIntrinsic.SliceOp create = (HirIntrinsic.SliceOp) createIn.op();
        String arrRefDesc = arrayRefInternalName(create.elemKind(), create.arrayClass());
        HirVar baseVar = synthVar(nextVarId, tag + "$base", fnId, PrimitiveKind.NONE, arrRefDesc);
        HirVar offVar = synthVar(nextVarId, tag + "$off", fnId, PrimitiveKind.INT, null);
        HirVar lenVar = synthVar(nextVarId, tag + "$len", fnId, PrimitiveKind.INT, null);
        temps.add(baseVar);
        temps.add(offVar);
        temps.add(lenVar);
        SliceCandidate cand = new SliceCandidate(null, createIn, create, baseVar, offVar, lenVar);
        emitSliceInit(cand, line, fnId, plan, nextVarId, rewrites, stmts, temps);
        return cand;
    }

    private static HirExpr buildScalarizedDef(
            SliceCandidate cand,
            HirExpr.Def def,
            int fnId,
            Map<Integer, SliceCandidate> plan,
            int[] nextVarId,
            int[] rewrites) {
        rewrites[0]++;
        List<HirExpr> stmts = new ArrayList<>();
        List<HirVar> localTemps = new ArrayList<>();
        emitSliceInit(cand, def.meta().line(), fnId, plan, nextVarId, rewrites, stmts, localTemps);
        return new HirExpr.Block(stmts, false, NO_NAMES, localTemps, -1, def.meta());
    }

    private static void emitSliceInit(
            SliceCandidate cand,
            int line,
            int fnId,
            Map<Integer, SliceCandidate> plan,
            int[] nextVarId,
            int[] rewrites,
            List<HirExpr> stmts,
            List<HirVar> localTemps) {
        HirExpr.Intrinsic createIn = cand.createIn();
        HirIntrinsic.SliceOp create = cand.createOp();
        ExprMeta refMeta = ExprMeta.of(line, PrimitiveKind.NONE).withNonNull(true);
        ExprMeta intMeta = ExprMeta.of(line, PrimitiveKind.INT);
        ExprMeta boolMeta = ExprMeta.of(line, PrimitiveKind.BOOL);

        HirExpr arrExpr = rewriteExpr(createIn.receiver(), fnId, plan, nextVarId, rewrites);
        stmts.add(
                new HirExpr.Def(
                        cand.baseVar().name(), LEXICAL_DEF, cand.baseVar(), arrExpr, refMeta));
        HirExpr readBase = new HirExpr.VarRead(cand.baseVar(), refMeta);
        HirExpr arrSize =
                HirExpr.Intrinsic.arrayOp(
                        LoweringTargets.ArrayOpKind.SIZE,
                        readBase,
                        create.receiverText(),
                        create.elemKind(),
                        create.elementType(),
                        create.arrayClass(),
                        create.componentClass(),
                        List.of(),
                        intMeta.withBounds(IntBounds.NON_NEGATIVE_INT));

        switch (create.kind()) {
            case OF_ARRAY -> {
                stmts.add(
                        new HirExpr.Def(
                                cand.offVar().name(),
                                LEXICAL_DEF,
                                cand.offVar(),
                                new HirExpr.Const(0, intMeta),
                                intMeta));
                stmts.add(
                        new HirExpr.Def(
                                cand.lenVar().name(),
                                LEXICAL_DEF,
                                cand.lenVar(),
                                arrSize,
                                intMeta));
            }
            case OF_RANGE -> {
                HirExpr startExpr =
                        rewriteExpr(createIn.args().get(0), fnId, plan, nextVarId, rewrites);
                HirExpr endExpr =
                        rewriteExpr(createIn.args().get(1), fnId, plan, nextVarId, rewrites);
                HirVar endVar = synthVar(nextVarId, "end", fnId, PrimitiveKind.INT, null);
                HirVar arrLenVar = synthVar(nextVarId, "arrLen", fnId, PrimitiveKind.INT, null);
                localTemps.add(endVar);
                localTemps.add(arrLenVar);
                stmts.add(
                        new HirExpr.Def(
                                cand.offVar().name(),
                                LEXICAL_DEF,
                                cand.offVar(),
                                startExpr,
                                intMeta));
                stmts.add(new HirExpr.Def(endVar.name(), LEXICAL_DEF, endVar, endExpr, intMeta));
                stmts.add(
                        new HirExpr.Def(
                                arrLenVar.name(), LEXICAL_DEF, arrLenVar, arrSize, intMeta));
                HirExpr readOff = new HirExpr.VarRead(cand.offVar(), intMeta);
                HirExpr readEnd = new HirExpr.VarRead(endVar, intMeta);
                HirExpr readArrLen = new HirExpr.VarRead(arrLenVar, intMeta);
                HirExpr cond =
                        or(
                                or(
                                        lt(readOff, new HirExpr.Const(0, intMeta), boolMeta),
                                        lt(readEnd, readOff, boolMeta),
                                        boolMeta),
                                gt(readEnd, readArrLen, boolMeta),
                                boolMeta);
                stmts.add(oobGuard(cond, create, readBase, line));
                HirExpr lenExpr =
                        new HirExpr.Binary(
                                HirExpr.BinaryOp.SUB, readEnd, readOff, "end", "start", intMeta);
                stmts.add(
                        new HirExpr.Def(
                                cand.lenVar().name(),
                                LEXICAL_DEF,
                                cand.lenVar(),
                                lenExpr,
                                intMeta));
            }
            case OF_LEN -> {
                HirExpr startExpr =
                        rewriteExpr(createIn.args().get(0), fnId, plan, nextVarId, rewrites);
                HirExpr lenExpr =
                        rewriteExpr(createIn.args().get(1), fnId, plan, nextVarId, rewrites);
                HirVar arrLenVar = synthVar(nextVarId, "arrLen", fnId, PrimitiveKind.INT, null);
                localTemps.add(arrLenVar);
                stmts.add(
                        new HirExpr.Def(
                                cand.offVar().name(),
                                LEXICAL_DEF,
                                cand.offVar(),
                                startExpr,
                                intMeta));
                stmts.add(
                        new HirExpr.Def(
                                cand.lenVar().name(),
                                LEXICAL_DEF,
                                cand.lenVar(),
                                lenExpr,
                                intMeta));
                stmts.add(
                        new HirExpr.Def(
                                arrLenVar.name(), LEXICAL_DEF, arrLenVar, arrSize, intMeta));
                HirExpr readOff = new HirExpr.VarRead(cand.offVar(), intMeta);
                HirExpr readLen = new HirExpr.VarRead(cand.lenVar(), intMeta);
                HirExpr readArrLen = new HirExpr.VarRead(arrLenVar, intMeta);
                HirExpr maxOff =
                        new HirExpr.Binary(
                                HirExpr.BinaryOp.SUB,
                                readArrLen,
                                readLen,
                                "arrLen",
                                "len",
                                intMeta);
                HirExpr cond =
                        or(
                                or(
                                        lt(readOff, new HirExpr.Const(0, intMeta), boolMeta),
                                        lt(readLen, new HirExpr.Const(0, intMeta), boolMeta),
                                        boolMeta),
                                gt(readOff, maxOff, boolMeta),
                                boolMeta);
                stmts.add(oobGuard(cond, create, readBase, line));
            }
            default -> throw new IllegalStateException("Unexpected slice create: " + create.kind());
        }
    }

    private static HirExpr rewriteSliceOp(
            HirExpr.Intrinsic in,
            HirIntrinsic.SliceOp op,
            SliceCandidate cand,
            int fnId,
            Map<Integer, SliceCandidate> plan,
            int[] nextVarId,
            int[] rewrites) {
        rewrites[0]++;
        int line = in.meta().line();
        ExprMeta refMeta = ExprMeta.of(line, PrimitiveKind.NONE).withNonNull(true);
        ExprMeta intMeta = ExprMeta.of(line, PrimitiveKind.INT);
        ExprMeta boolMeta = ExprMeta.of(line, PrimitiveKind.BOOL);
        HirExpr readBase = new HirExpr.VarRead(cand.baseVar(), refMeta);
        HirExpr readOff = new HirExpr.VarRead(cand.offVar(), intMeta);
        HirExpr readLen = new HirExpr.VarRead(cand.lenVar(), intMeta);

        return switch (op.kind()) {
            case SIZE -> new HirExpr.VarRead(cand.lenVar(), in.meta());
            default -> {
                LoweringTargets.ArrayOpKind arrKind = toArrayOpKind(op.kind());
                int width = byteOpWidth(op.kind());
                HirExpr idxExpr = rewriteExpr(in.args().get(0), fnId, plan, nextVarId, rewrites);
                List<HirVar> temps = new ArrayList<>();
                List<HirExpr> stmts = new ArrayList<>();
                HirExpr idxRead;
                if (idxExpr instanceof HirExpr.VarRead || idxExpr instanceof HirExpr.Const) {
                    idxRead = idxExpr;
                } else {
                    HirVar idxVar = synthVar(nextVarId, "idx", fnId, PrimitiveKind.INT, null);
                    temps.add(idxVar);
                    stmts.add(
                            new HirExpr.Def(idxVar.name(), LEXICAL_DEF, idxVar, idxExpr, intMeta));
                    idxRead = new HirExpr.VarRead(idxVar, intMeta);
                }
                List<HirExpr> arrArgs = new ArrayList<>(in.args().size());
                HirExpr absIdx =
                        new HirExpr.Binary(
                                HirExpr.BinaryOp.ADD, readOff, idxRead, "off", "idx", intMeta);
                arrArgs.add(absIdx);
                for (int i = 1; i < in.args().size(); i++) {
                    arrArgs.add(rewriteExpr(in.args().get(i), fnId, plan, nextVarId, rewrites));
                }
                HirExpr oobCond;
                if (width == 1) {
                    oobCond =
                            or(
                                    lt(idxRead, new HirExpr.Const(0, intMeta), boolMeta),
                                    gte(idxRead, readLen, boolMeta),
                                    boolMeta);
                } else {
                    HirExpr maxOff =
                            new HirExpr.Binary(
                                    HirExpr.BinaryOp.SUB,
                                    readLen,
                                    new HirExpr.Const(width, intMeta),
                                    "len",
                                    String.valueOf(width),
                                    intMeta);
                    oobCond =
                            or(
                                    or(
                                            lt(idxRead, new HirExpr.Const(0, intMeta), boolMeta),
                                            lt(
                                                    readLen,
                                                    new HirExpr.Const(width, intMeta),
                                                    boolMeta),
                                            boolMeta),
                                    gt(idxRead, maxOff, boolMeta),
                                    boolMeta);
                }
                stmts.add(oobGuard(oobCond, op, readBase, line));
                stmts.add(
                        HirExpr.Intrinsic.arrayOp(
                                arrKind,
                                readBase,
                                op.receiverText(),
                                op.elemKind(),
                                op.elementType(),
                                op.arrayClass(),
                                op.componentClass(),
                                arrArgs,
                                in.meta()));
                yield new HirExpr.Block(stmts, false, NO_NAMES, temps, -1, in.meta());
            }
        };
    }

    private static HirExpr oobGuard(
            HirExpr oobCond, HirIntrinsic.SliceOp op, HirExpr readBase, int line) {
        ExprMeta voidMeta = ExprMeta.of(line, PrimitiveKind.NONE);
        ExprMeta intMeta = ExprMeta.of(line, PrimitiveKind.INT);
        HirExpr throwOob =
                HirExpr.Intrinsic.arrayOp(
                        LoweringTargets.ArrayOpKind.GET,
                        readBase,
                        op.receiverText(),
                        op.elemKind(),
                        op.elementType(),
                        op.arrayClass(),
                        op.componentClass(),
                        List.of(new HirExpr.Const(-1, intMeta)),
                        ExprMeta.of(line, op.elemKind()));
        return new HirExpr.If(
                oobCond,
                new HirExpr.Block(
                        List.of(throwOob, new HirExpr.Const(null, voidMeta)),
                        false,
                        NO_NAMES,
                        List.of(),
                        -1,
                        voidMeta),
                new HirExpr.Const(null, voidMeta),
                voidMeta);
    }

    private static HirExpr lt(HirExpr a, HirExpr b, ExprMeta meta) {
        return new HirExpr.Binary(HirExpr.BinaryOp.LT, a, b, "", "", meta);
    }

    private static HirExpr gt(HirExpr a, HirExpr b, ExprMeta meta) {
        return new HirExpr.Binary(HirExpr.BinaryOp.GT, a, b, "", "", meta);
    }

    private static HirExpr gte(HirExpr a, HirExpr b, ExprMeta meta) {
        return new HirExpr.Binary(HirExpr.BinaryOp.GTE, a, b, "", "", meta);
    }

    private static HirExpr or(HirExpr a, HirExpr b, ExprMeta meta) {
        return new HirExpr.Logic(HirExpr.LogicOp.OR, a, b, meta);
    }

    private static int byteOpWidth(LoweringTargets.SliceOpKind kind) {
        return BYTE_OP_WIDTHS.getOrDefault(kind, 1);
    }

    private static LoweringTargets.ArrayOpKind toArrayOpKind(LoweringTargets.SliceOpKind kind) {
        return TO_ARRAY_OP.get(kind);
    }
}
