package org.babblelang.opt.hir;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirClass;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFieldTarget;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.opt.HirEffectAnalysis;
import org.babblelang.opt.HirLiterally;
import org.babblelang.opt.HirPass;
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
        Set<String> initBindings =
                HirEffectAnalysis.findDefinitelyInitializedTopLevelBindings(module);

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
            Set<Integer> reusableVars = findReusableTensorVars(fn);
            List<HirExpr> body =
                    HirRewriter.rewriteList(
                            fn.body(),
                            s ->
                                    rewriteTensorReuse(
                                            rewriteCollections(s, rewrites),
                                            reusableVars,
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
        if (!(cur instanceof HirExpr.Call c
                && c.target() instanceof HirCallTarget.CoreCollection cc)) {
            return cur;
        }
        String kind = cc.collectionKind();
        if (!"list".equals(kind) && !"set".equals(kind) && !"map".equals(kind)) {
            return cur;
        }
        if (c.args().size() != 1 || !"from".equals(c.args().get(0).name())) {
            return cur;
        }
        HirExpr fromVal = c.args().get(0).value();
        if (!(fromVal instanceof HirExpr.Annotation a
                && a.op() instanceof org.babblelang.ir.hir.AnnotationOp.Move)) {
            return cur;
        }
        if (a.meta().deeplyImmutable()) {
            return cur;
        }
        // EffectChecker guarantees every Move targets a statically unique, unaliased local variable
        // that is marked MOVED immediately after this expression.
        rewrites[0]++;
        return HirExpr.Call.coreCollection(kind + "$reuse", c.args(), c.meta());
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
        if (expr instanceof HirExpr.FieldGet g
                && g.target() instanceof HirFieldTarget.ThisField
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
        expr.forEachChild(c -> checkUniqueParamEscapes(c, uniqueVarIds, disqualified));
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
                        || HirEffectAnalysis.isPureNothrowTerminating(r.classRef(), module);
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
        expr.forEachChild(c -> countParamReads(c, candidates, counts, disqualified));
    }

    static Set<Integer> findReusableTensorVars(HirFunction fn) {
        if (fn == null) {
            return Set.of();
        }
        Set<Integer> reusableVars = new HashSet<>(findSingleUseUniqueParams(fn));
        reusableVars.addAll(findSingleUseFreshLocalTensors(fn));
        return reusableVars;
    }

    private static Set<Integer> findSingleUseFreshLocalTensors(HirFunction fn) {
        Set<Integer> paramIds = new HashSet<>();
        for (HirParam p : fn.params()) {
            if (p.var() != null) {
                paramIds.add(p.var().id());
            }
        }
        Map<Integer, Integer> declLoopScope = new HashMap<>();
        Set<Integer> disqualified = new HashSet<>();
        int[] nextLoopScope = {1};
        collectFreshLocalTensorDefs(
                fn.body(), paramIds, 0, nextLoopScope, declLoopScope, disqualified);
        declLoopScope.keySet().removeAll(disqualified);
        if (declLoopScope.isEmpty()) {
            return Set.of();
        }
        Set<Integer> candidates = declLoopScope.keySet();
        int[] walkLoopScope = {1};
        Map<Integer, Integer> counts =
                countStmtsPathSensitive(
                        fn.body(), candidates, declLoopScope, 0, walkLoopScope, disqualified);
        Set<Integer> eligible = new HashSet<>();
        for (int id : candidates) {
            if (!disqualified.contains(id) && counts.getOrDefault(id, 0) == 1) {
                eligible.add(id);
            }
        }
        return eligible;
    }

    private static void collectFreshLocalTensorDefs(
            List<HirExpr> stmts,
            Set<Integer> paramIds,
            int loopScope,
            int[] nextLoopScope,
            Map<Integer, Integer> declLoopScope,
            Set<Integer> disqualified) {
        for (HirExpr s : stmts) {
            collectFreshLocalTensorDefsExpr(
                    s, paramIds, loopScope, nextLoopScope, declLoopScope, disqualified);
        }
    }

    private static void collectFreshLocalTensorDefsExpr(
            HirExpr expr,
            Set<Integer> paramIds,
            int loopScope,
            int[] nextLoopScope,
            Map<Integer, Integer> declLoopScope,
            Set<Integer> disqualified) {
        if (expr == null || expr instanceof HirExpr.Literally) {
            return;
        }
        if (expr instanceof HirExpr.Def d && d.var() != null) {
            int vid = d.var().id();
            if (!paramIds.contains(vid)
                    && !d.var().cell()
                    && !d.var().isCaptured()
                    && d.var().kind() == org.babblelang.analysis.model.VariableKind.DEFINITION
                    && d.value() != null
                    && isFreshLocalTensorProducer(d.value())) {
                if (declLoopScope.containsKey(vid)) {
                    disqualified.add(vid);
                } else {
                    declLoopScope.put(vid, loopScope);
                }
            } else {
                disqualified.add(vid);
            }
            collectFreshLocalTensorDefsExpr(
                    d.value(), paramIds, loopScope, nextLoopScope, declLoopScope, disqualified);
            return;
        }
        if (expr instanceof HirExpr.VarAssign a && a.var() != null) {
            disqualified.add(a.var().id());
            collectFreshLocalTensorDefsExpr(
                    a.value(), paramIds, loopScope, nextLoopScope, declLoopScope, disqualified);
            return;
        }
        if (expr instanceof HirExpr.While w) {
            int innerScope = nextLoopScope[0]++;
            collectFreshLocalTensorDefsExpr(
                    w.cond(), paramIds, innerScope, nextLoopScope, declLoopScope, disqualified);
            collectFreshLocalTensorDefsExpr(
                    w.body(), paramIds, innerScope, nextLoopScope, declLoopScope, disqualified);
            return;
        }
        if (expr instanceof HirExpr.For f) {
            if (f.countedRange() != null) {
                collectFreshLocalTensorDefsExpr(
                        f.countedRange().start(),
                        paramIds,
                        loopScope,
                        nextLoopScope,
                        declLoopScope,
                        disqualified);
                collectFreshLocalTensorDefsExpr(
                        f.countedRange().end(),
                        paramIds,
                        loopScope,
                        nextLoopScope,
                        declLoopScope,
                        disqualified);
                collectFreshLocalTensorDefsExpr(
                        f.countedRange().step(),
                        paramIds,
                        loopScope,
                        nextLoopScope,
                        declLoopScope,
                        disqualified);
            } else {
                collectFreshLocalTensorDefsExpr(
                        f.iterable(),
                        paramIds,
                        loopScope,
                        nextLoopScope,
                        declLoopScope,
                        disqualified);
            }
            int innerScope = nextLoopScope[0]++;
            collectFreshLocalTensorDefs(
                    f.body(), paramIds, innerScope, nextLoopScope, declLoopScope, disqualified);
            return;
        }
        expr.forEachChild(c -> {
            collectFreshLocalTensorDefsExpr(
                    c, paramIds, loopScope, nextLoopScope, declLoopScope, disqualified);
        });
    }

    private static boolean isFreshLocalTensorProducer(HirExpr e) {
        if (e instanceof HirExpr.TensorFusedKernel) {
            return true;
        }
        if (!(e instanceof HirExpr.Intrinsic in
                && in.op() instanceof org.babblelang.ir.hir.HirIntrinsic.TensorOp to)) {
            return false;
        }
        return switch (to.plan().kind()) {
            case FACTORY_ZEROS,
                    FACTORY_ONES,
                    FACTORY_EYE,
                    FACTORY_FULL,
                    FACTORY_OF,
                    FACTORY_ARANGE,
                    FACTORY_RAND,
                    FACTORY_FROM_ARRAY,
                    FACTORY_FROM_UNIQUE,
                    FACTORY_CONCAT,
                    FACTORY_STACK,
                    FACTORY_WHERE,
                    FACTORY_EINSUM,
                    OP_REPEAT_INTERLEAVE,
                    OP_UNARY,
                    OP_SIGN,
                    OP_BINARY,
                    OP_CLAMP,
                    OP_REDUCE,
                    OP_GATHER,
                    OP_SCATTER_ADD,
                    OP_VIEW_BACKWARD,
                    OP_TAKE_ALONG,
                    OP_PUT_ALONG,
                    OP_MATMUL,
                    OP_MATMUL_ACCUM,
                    OP_MATMUL_INDEXED,
                    OP_MATMUL_NT,
                    OP_MATMUL_TN,
                    OP_MATMUL_BIAS,
                    OP_MATMUL_SCALE,
                    OP_MATMUL_MULTI_GET,
                    OP_TENSOR_PAIR_GET,
                    OP_DOT,
                    OP_RMS_NORM,
                    OP_RMS_NORM_DIV,
                    OP_ADD_RMS_NORM,
                    OP_ADD_RMS_NORM_DIV,
                    OP_LAYER_NORM,
                    OP_ADD_LAYER_NORM,
                    OP_SOFTMAX,
                    OP_LOG_SOFTMAX,
                    OP_FLASH_ATTENTION,
                    BUILDER_BUILD ->
                    true;
            default -> false;
        };
    }

    private static Map<Integer, Integer> countStmtsPathSensitive(
            List<HirExpr> stmts,
            Set<Integer> candidates,
            Map<Integer, Integer> declLoopScope,
            int loopScope,
            int[] nextLoopScope,
            Set<Integer> disqualified) {
        Map<Integer, Integer> total = new HashMap<>();
        for (HirExpr s : stmts) {
            mergeSum(
                    total,
                    countExprPathSensitive(
                            s, candidates, declLoopScope, loopScope, nextLoopScope, disqualified));
        }
        return total;
    }

    private static Map<Integer, Integer> countExprPathSensitive(
            HirExpr expr,
            Set<Integer> candidates,
            Map<Integer, Integer> declLoopScope,
            int loopScope,
            int[] nextLoopScope,
            Set<Integer> disqualified) {
        if (expr == null) {
            return Map.of();
        }
        if (expr instanceof HirExpr.Literally l) {
            Set<Integer> touched = new HashSet<>();
            HirLiterally.collectVarIds(l.body(), touched);
            touched.retainAll(candidates);
            disqualified.addAll(touched);
            return Map.of();
        }
        if (expr instanceof HirExpr.VarRead vr) {
            int id = vr.var().id();
            if (candidates.contains(id)) {
                if (declLoopScope.getOrDefault(id, -1) != loopScope) {
                    disqualified.add(id);
                    return Map.of();
                }
                return Map.of(id, 1);
            }
            return Map.of();
        }
        if (expr instanceof HirExpr.If iff) {
            Map<Integer, Integer> res =
                    new HashMap<>(
                            countExprPathSensitive(
                                    iff.cond(),
                                    candidates,
                                    declLoopScope,
                                    loopScope,
                                    nextLoopScope,
                                    disqualified));
            Map<Integer, Integer> thenC =
                    countExprPathSensitive(
                            iff.thenBranch(),
                            candidates,
                            declLoopScope,
                            loopScope,
                            nextLoopScope,
                            disqualified);
            Map<Integer, Integer> elseC =
                    countExprPathSensitive(
                            iff.elseBranch(),
                            candidates,
                            declLoopScope,
                            loopScope,
                            nextLoopScope,
                            disqualified);
            Map<Integer, Integer> branchMax = new HashMap<>(thenC);
            for (Map.Entry<Integer, Integer> e : elseC.entrySet()) {
                branchMax.merge(e.getKey(), e.getValue(), Math::max);
            }
            mergeSum(res, branchMax);
            return res;
        }
        if (expr instanceof HirExpr.While w) {
            int innerScope = nextLoopScope[0]++;
            Map<Integer, Integer> res = new HashMap<>();
            mergeSum(
                    res,
                    countExprPathSensitive(
                            w.cond(),
                            candidates,
                            declLoopScope,
                            innerScope,
                            nextLoopScope,
                            disqualified));
            mergeSum(
                    res,
                    countExprPathSensitive(
                            w.body(),
                            candidates,
                            declLoopScope,
                            innerScope,
                            nextLoopScope,
                            disqualified));
            return res;
        }
        if (expr instanceof HirExpr.For f) {
            Map<Integer, Integer> res = new HashMap<>();
            if (f.countedRange() != null) {
                mergeSum(
                        res,
                        countExprPathSensitive(
                                f.countedRange().start(),
                                candidates,
                                declLoopScope,
                                loopScope,
                                nextLoopScope,
                                disqualified));
                mergeSum(
                        res,
                        countExprPathSensitive(
                                f.countedRange().end(),
                                candidates,
                                declLoopScope,
                                loopScope,
                                nextLoopScope,
                                disqualified));
                mergeSum(
                        res,
                        countExprPathSensitive(
                                f.countedRange().step(),
                                candidates,
                                declLoopScope,
                                loopScope,
                                nextLoopScope,
                                disqualified));
            } else {
                mergeSum(
                        res,
                        countExprPathSensitive(
                                f.iterable(),
                                candidates,
                                declLoopScope,
                                loopScope,
                                nextLoopScope,
                                disqualified));
            }
            int innerScope = nextLoopScope[0]++;
            mergeSum(
                    res,
                    countStmtsPathSensitive(
                            f.body(),
                            candidates,
                            declLoopScope,
                            innerScope,
                            nextLoopScope,
                            disqualified));
            return res;
        }
        Map<Integer, Integer> res = new HashMap<>();
        expr.forEachChild(c -> {
            mergeSum(
                    res,
                    countExprPathSensitive(
                            c, candidates, declLoopScope, loopScope, nextLoopScope, disqualified));
        });
        return res;
    }

    private static void mergeSum(Map<Integer, Integer> dst, Map<Integer, Integer> src) {
        for (Map.Entry<Integer, Integer> e : src.entrySet()) {
            dst.merge(e.getKey(), e.getValue(), Integer::sum);
        }
    }

    private HirExpr rewriteTensorReuse(
            HirExpr expr, Set<Integer> singleUseUniqueParams, int[] rewrites) {
        if (expr instanceof HirExpr.Literally) {
            return expr; // BIP048-D5
        }
        HirExpr cur =
                HirRewriter.rewriteChildren(
                        expr, c -> rewriteTensorReuse(c, singleUseUniqueParams, rewrites));
        if (cur instanceof HirExpr.Intrinsic in
                && in.op() instanceof org.babblelang.ir.hir.HirIntrinsic.TensorOp op
                && !op.reuseFirstUnique()) {
            var plan = op.plan();
            boolean eligible =
                    switch (plan.kind()) {
                        case OP_UNARY,
                                OP_SIGN,
                                OP_SLICE_UPDATE,
                                OP_SCATTER_ADD,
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
            if (eligible && isReusableUniqueTensor(in.receiver(), singleUseUniqueParams)) {
                rewrites[0]++;
                return in.withOp(op.withReuse(true));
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

    static boolean isReusableUniqueTensor(HirExpr expr, Set<Integer> singleUseUniqueParams) {
        if (expr instanceof HirExpr.Annotation a
                && a.op() instanceof org.babblelang.ir.hir.AnnotationOp.Move) {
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
