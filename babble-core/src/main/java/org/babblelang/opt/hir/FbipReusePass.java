package org.babblelang.opt.hir;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.ir.hir.HirClass;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.opt.HirLiterally;
import org.babblelang.opt.HirPass;
import org.babblelang.opt.HirPurity;
import org.babblelang.opt.HirRewriter;
import org.babblelang.opt.PassContext;

/**
 * {@code O10} — Functional-but-in-place (FBIP) reuse optimization backed by {@code BIP007-I2}
 * static uniqueness analysis ({@code BIP014-I4}).
 *
 * <p>Rewrites two safe allocation-avoiding patterns:
 *
 * <ol>
 *   <li><b>Collection reuse</b>: {@code list(from: move(xs))}, {@code set(from: move(s))}, and
 *       {@code map(from: move(m))} where {@code move(...)} is proven statically unique and
 *       non-frozen by {@code EffectChecker} lower to {@code list$reuse}/{@code set$reuse}/ {@code
 *       map$reuse} ({@code CoreCollections.*ReuseOrCopy}).
 *   <li><b>Mutable {@code record} in-place reuse</b>: inside a frame-scoped function taking a
 *       {@code unique} parameter {@code p: R} of a non-deeply-immutable local {@code fastRecord}
 *       {@code R} (so {@code EffectChecker} strictly forbids aliased callers), when {@code p} never
 *       escapes or mutates and a same-type {@link HirExpr.DirectNew} appears in function tail
 *       position, rewrites that {@code RecordNew} to {@link HirExpr.RecordReuse} mutating {@code
 *       p}'s fields in place after evaluating all field arguments.
 * </ol>
 */
public final class FbipReusePass implements HirPass {
    @Override
    public String name() {
        return "FbipReuse";
    }

    @Override
    public Result run(HirModule module, PassContext context) {
        int[] rewrites = {0};
        Set<String> initBindings = HirPurity.findDefinitelyInitializedTopLevelBindings(module);

        List<HirExpr> newTop =
                HirRewriter.rewriteList(
                        module.topLevelStatements(),
                        s ->
                                rewriteTensorReuse(
                                        rewriteCollections(s, rewrites), Set.of(), rewrites));

        Map<Integer, HirFunction> newFns = new LinkedHashMap<>();
        boolean fnChanged = false;
        for (Map.Entry<Integer, HirFunction> e : module.functions().entrySet()) {
            HirFunction fn = e.getValue();
            Set<Integer> singleUseUniqueParams = findSingleUseUniqueParams(fn);
            List<HirExpr> body =
                    HirRewriter.rewriteList(
                            fn.body(),
                            s ->
                                    rewriteTensorReuse(
                                            rewriteCollections(s, rewrites),
                                            singleUseUniqueParams,
                                            rewrites));
            if (!fn.namespaceScope() && !context.target().isWasm()) {
                body = rewriteTailRecordReuse(fn, body, module, initBindings, rewrites);
            }
            if (body != fn.body()) {
                fnChanged = true;
                fn = fn.withBody(body);
            }
            newFns.put(e.getKey(), fn);
        }

        if (rewrites[0] == 0 && newTop == module.topLevelStatements() && !fnChanged) {
            return Result.unchanged(module);
        }
        return new Result(
                module.withUpdates(
                        newTop,
                        newFns,
                        module.classes(),
                        module.interfaces(),
                        module.nextVarId(),
                        module.nextOwnerId()),
                rewrites[0]);
    }

    // ---------------------------------------------------------------- Pattern A: collection FBIP
    // reuse

    private HirExpr rewriteCollections(HirExpr expr, int[] rewrites) {
        if (expr instanceof HirExpr.Literally) {
            return expr; // BIP048-D5
        }
        HirExpr cur = HirRewriter.rewriteChildren(expr, c -> rewriteCollections(c, rewrites));
        if (!(cur instanceof HirExpr.CoreCollectionCall c)) {
            return cur;
        }
        String kind = c.collectionKind();
        if (!"list".equals(kind) && !"set".equals(kind) && !"map".equals(kind)) {
            return cur;
        }
        if (c.args().size() != 1 || !"from".equals(c.args().get(0).name())) {
            return cur;
        }
        HirExpr fromVal = c.args().get(0).value();
        if (!(fromVal instanceof HirExpr.Move m)) {
            return cur;
        }
        if (m.meta().deeplyImmutable()) {
            return cur;
        }
        // EffectChecker guarantees every Move targets a statically unique, unaliased local variable
        // that is marked MOVED immediately after this expression.
        rewrites[0]++;
        return new HirExpr.CoreCollectionCall(kind + "$reuse", c.args(), c.meta());
    }

    // ---------------------------------------------------------------- Pattern B: unique record
    // in-place reuse

    private List<HirExpr> rewriteTailRecordReuse(
            HirFunction fn,
            List<HirExpr> body,
            HirModule module,
            Set<String> initBindings,
            int[] rewrites) {
        if (body.isEmpty()) {
            return body;
        }
        // Collect unique parameters whose type is a local fastRecord.
        Map<String, HirParam> uniqueByTypeId = new HashMap<>();
        Set<Integer> uniqueParamVarIds = new HashSet<>();
        for (HirParam p : fn.params()) {
            if (!p.isUnique()
                    || p.recordTypeId() == null
                    || p.var() == null
                    || p.var().isCaptured()) {
                continue;
            }
            HirClass cls = findLocalFastRecord(module, p.recordTypeId());
            if (cls == null) {
                continue;
            }
            // If two params share the same record type, keep the first eligible one.
            if (!uniqueByTypeId.containsKey(p.recordTypeId())) {
                uniqueByTypeId.put(p.recordTypeId(), p);
                uniqueParamVarIds.add(p.var().id());
            }
        }
        if (uniqueByTypeId.isEmpty()) {
            return body;
        }

        // Verify which unique params never escape or get reassigned anywhere in body:
        // every read of p.var() must be a valid ThisFieldGet (so p itself is never stored into a
        // field,
        // passed as an argument, returned directly, or placed inside the reused record creating a
        // cycle).
        Set<Integer> disqualified = new HashSet<>();
        for (HirExpr s : body) {
            checkUniqueParamEscapes(s, uniqueParamVarIds, disqualified);
        }
        uniqueByTypeId.values().removeIf(p -> disqualified.contains(p.var().id()));
        if (uniqueByTypeId.isEmpty()) {
            return body;
        }

        int last = body.size() - 1;
        HirExpr oldTail = body.get(last);
        HirExpr newTail = rewriteTailExpr(oldTail, uniqueByTypeId, module, initBindings, rewrites);
        if (newTail == oldTail) {
            return body;
        }
        List<HirExpr> out = new java.util.ArrayList<>(body);
        out.set(last, newTail);
        return out;
    }

    private static HirClass findLocalFastRecord(HirModule module, String typeId) {
        for (HirClass cls : module.classes().values()) {
            if (cls.fastRecord() && cls.shape().id().equals(typeId)) {
                return cls;
            }
        }
        return null;
    }

    private static void checkUniqueParamEscapes(
            HirExpr expr, Set<Integer> uniqueVarIds, Set<Integer> disqualified) {
        if (expr == null) return;
        if (expr instanceof HirExpr.Literally l) {
            // BIP048-D6: a unique record a literally (...) body touches is not reused in place.
            Set<Integer> touched = new HashSet<>();
            HirLiterally.collectVarIds(l.body(), touched);
            touched.retainAll(uniqueVarIds);
            disqualified.addAll(touched);
            return;
        }
        if (expr instanceof HirExpr.ThisFieldGet g
                && g.receiver() instanceof HirExpr.VarRead vr
                && uniqueVarIds.contains(vr.var().id())) {
            return;
        }
        if (expr instanceof HirExpr.VarRead vr) {
            if (uniqueVarIds.contains(vr.var().id())) {
                disqualified.add(vr.var().id());
            }
            return;
        }
        if (expr instanceof HirExpr.VarAssign a) {
            if (uniqueVarIds.contains(a.var().id())) {
                disqualified.add(a.var().id());
            }
            checkUniqueParamEscapes(a.value(), uniqueVarIds, disqualified);
            return;
        }
        HirRewriter.rewriteChildren(
                expr,
                c -> {
                    checkUniqueParamEscapes(c, uniqueVarIds, disqualified);
                    return c;
                });
    }

    private HirExpr rewriteTailExpr(
            HirExpr expr,
            Map<String, HirParam> uniqueByTypeId,
            HirModule module,
            Set<String> initBindings,
            int[] rewrites) {
        if (expr == null) return null;
        if (expr instanceof HirExpr.DirectNew r) {
            return tryConvertToReuse(r, uniqueByTypeId, module, initBindings, rewrites);
        }
        if (expr instanceof HirExpr.Block b
                && !b.opensNamespaceScope()
                && !b.statements().isEmpty()) {
            int last = b.statements().size() - 1;
            HirExpr oldLast = b.statements().get(last);
            HirExpr newLast =
                    rewriteTailExpr(oldLast, uniqueByTypeId, module, initBindings, rewrites);
            if (newLast != oldLast) {
                List<HirExpr> ns = new java.util.ArrayList<>(b.statements());
                ns.set(last, newLast);
                return new HirExpr.Block(
                        ns,
                        b.opensNamespaceScope(),
                        b.declaredNames(),
                        b.declaredVars(),
                        b.innerWideningRank(),
                        b.meta());
            }
            return b;
        }
        if (expr instanceof HirExpr.If i) {
            HirExpr nt =
                    rewriteTailExpr(i.thenBranch(), uniqueByTypeId, module, initBindings, rewrites);
            HirExpr ne =
                    i.elseBranch() != null
                            ? rewriteTailExpr(
                                    i.elseBranch(), uniqueByTypeId, module, initBindings, rewrites)
                            : null;
            if (nt != i.thenBranch() || ne != i.elseBranch()) {
                return new HirExpr.If(i.cond(), nt, ne, i.meta());
            }
            return i;
        }
        if (expr instanceof HirExpr.Return ret) {
            HirExpr nv =
                    rewriteTailExpr(ret.value(), uniqueByTypeId, module, initBindings, rewrites);
            if (nv != ret.value()) {
                return new HirExpr.Return(nv, ret.meta());
            }
            return ret;
        }
        return expr;
    }

    private HirExpr tryConvertToReuse(
            HirExpr.DirectNew r,
            Map<String, HirParam> uniqueByTypeId,
            HirModule module,
            Set<String> initBindings,
            int[] rewrites) {
        // Soundness gate: EffectChecker enforces strict unaliased uniqueness on unique params ONLY
        // when the record type is NOT deeply immutable (i.e. contains at least one mutable field).
        if (!r.plainRecord()
                || r.ctorIndex() != 0
                || r.meta().deeplyImmutable()
                || r.classId() < 0) {
            return r;
        }
        HirParam targetParam = uniqueByTypeId.get(r.classTypeId());
        if (targetParam == null) {
            return r;
        }
        HirClass cls = module.clazz(r.classId());
        if (cls == null
                || !cls.fastRecord()
                || r.args().size() != cls.params().size()
                || (r.binding() != null && !r.binding().isIdentityPositional())) {
            return r;
        }
        boolean classRefPure =
                (r.classRef() instanceof HirExpr.NameRead nr && initBindings.contains(nr.name()))
                        || HirPurity.isPureNothrowTerminating(r.classRef(), module);
        if (!classRefPure) {
            return r;
        }
        rewrites[0]++;
        HirExpr targetRead = new HirExpr.VarRead(targetParam.var(), r.meta());
        return new HirExpr.RecordReuse(
                targetRead,
                r.classId(),
                r.classTypeId(),
                r.classJvmName(),
                r.paramKinds(),
                r.args(),
                r.meta());
    }

    // ---------------------------------------------------------------- Pattern C: const unique
    // tensor in-place reuse (BIP033-I5)

    private static Set<Integer> findSingleUseUniqueParams(HirFunction fn) {
        Set<Integer> candidates = new HashSet<>();
        for (HirParam p : fn.params()) {
            if (p.isUnique() && p.var() != null && !p.var().isCaptured()) {
                candidates.add(p.var().id());
            }
        }
        if (candidates.isEmpty()) {
            return Set.of();
        }
        Map<Integer, Integer> readCounts = new HashMap<>();
        Set<Integer> disqualified = new HashSet<>();
        for (HirExpr stmt : fn.body()) {
            countParamReads(stmt, candidates, readCounts, disqualified);
        }
        Set<Integer> eligible = new HashSet<>();
        for (int id : candidates) {
            if (!disqualified.contains(id) && readCounts.getOrDefault(id, 0) == 1) {
                eligible.add(id);
            }
        }
        return eligible;
    }

    private static void countParamReads(
            HirExpr expr,
            Set<Integer> candidates,
            Map<Integer, Integer> counts,
            Set<Integer> disqualified) {
        if (expr == null) return;
        if (expr instanceof HirExpr.Literally l) {
            Set<Integer> touched = new HashSet<>();
            HirLiterally.collectVarIds(l.body(), touched);
            touched.retainAll(candidates);
            disqualified.addAll(touched);
            return;
        }
        if (expr instanceof HirExpr.VarRead vr && candidates.contains(vr.var().id())) {
            counts.merge(vr.var().id(), 1, Integer::sum);
            return;
        }
        if (expr instanceof HirExpr.VarAssign a && candidates.contains(a.var().id())) {
            disqualified.add(a.var().id());
        }
        if (expr instanceof HirExpr.While || expr instanceof HirExpr.For) {
            // Any read inside a loop may execute multiple times.
            Set<Integer> inLoop = new HashSet<>();
            HirLiterally.collectVarIds(expr, inLoop);
            inLoop.retainAll(candidates);
            disqualified.addAll(inLoop);
            return;
        }
        HirRewriter.rewriteChildren(
                expr,
                c -> {
                    countParamReads(c, candidates, counts, disqualified);
                    return c;
                });
    }

    private HirExpr rewriteTensorReuse(
            HirExpr expr, Set<Integer> singleUseUniqueParams, int[] rewrites) {
        if (expr instanceof HirExpr.Literally) {
            return expr; // BIP048-D5
        }
        HirExpr cur =
                HirRewriter.rewriteChildren(
                        expr, c -> rewriteTensorReuse(c, singleUseUniqueParams, rewrites));
        if (cur instanceof HirExpr.TensorOp op && !op.reuseFirstUnique()) {
            var plan = op.plan();
            boolean eligible =
                    switch (plan.kind()) {
                        case OP_UNARY,
                                OP_SLICE_UPDATE,
                                OP_ADD_RMS_NORM,
                                OP_ADD_RMS_NORM_DIV,
                                OP_ADD_RMS_NORM_PAIR,
                                OP_ADD_RMS_NORM_DIV_PAIR,
                                OP_ADD_LAYER_NORM,
                                OP_ADD_LAYER_NORM_PAIR ->
                                true;
                        case OP_BINARY ->
                                !plan.scalarOnLeft()
                                        && plan.leftBroadcastMap() == null
                                        && !isComparisonOp(plan.opDetail());
                        default -> false;
                    };
            if (eligible && isReusableUniqueTensor(op.target(), singleUseUniqueParams)) {
                rewrites[0]++;
                return op.withReuse(true);
            }
        }
        if (cur instanceof HirExpr.TensorFusedKernel fk
                && !fk.reuseFirstUnique()
                && !fk.inputs().isEmpty()
                && isReusableUniqueTensor(fk.inputs().get(0), singleUseUniqueParams)) {
            rewrites[0]++;
            return fk.withReuse(true);
        }
        return cur;
    }

    private static boolean isReusableUniqueTensor(
            HirExpr expr, Set<Integer> singleUseUniqueParams) {
        if (expr instanceof HirExpr.Move) {
            return true;
        }
        if (expr instanceof HirExpr.VarRead vr && singleUseUniqueParams.contains(vr.var().id())) {
            return true;
        }
        return TensorOptPass.isKnownContiguousProducer(expr);
    }

    private static boolean isComparisonOp(String op) {
        return "EQ".equals(op)
                || "NE".equals(op)
                || "LT".equals(op)
                || "LE".equals(op)
                || "GT".equals(op)
                || "GE".equals(op);
    }
}
