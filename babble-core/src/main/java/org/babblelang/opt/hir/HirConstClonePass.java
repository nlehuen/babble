package org.babblelang.opt.hir;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.effects.Effect;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirCaptureFreeAnalysis;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.HirPass;
import org.babblelang.opt.HirRewriter;
import org.babblelang.opt.PassContext;
import org.babblelang.runtime.jvm.Truth;

/**
 * {@code -O2} bounded constant-argument and {@code borrowed} lambda function cloning pass ({@code
 * BIP078-D4}, {@code BIP096-I3}).
 *
 * <p>When a capture-free {@link HirCallTarget.DirectBabble} passes a constant {@code bool} or
 * {@code int} argument whose formal parameter controls an {@link HirExpr.If} or {@link
 * HirExpr.Match} inside a small/medium callee, or passes a {@code borrowed} capture-free {@link
 * HirExpr.FunctionRef} called via {@link HirCallTarget.Dynamic} inside the callee, synthesizes a
 * specialized clone with the constant/lambda substituted, dead branches pruned, and {@code Dynamic}
 * calls devirtualized to {@code DirectBabble}. A contiguous slice passed for a parameter on whose
 * {@code isContiguous()} the callee branches counts as a constant too ({@code BIP108-D12}).
 * Strictly bounded ({@value #MAX_CLONES_PER_CALLEE} clones per callee, {@value #MAX_CLONE_NODES}
 * max callee HIR nodes, accepted only when branch pruning strictly shrinks HIR node count or
 * devirtualizes at least one {@code Dynamic} call) and 100% semantically transparent across all
 * backends.
 */
public final class HirConstClonePass implements HirPass {
    static final int MAX_CLONE_NODES = 600;
    static final int MAX_CLONES_PER_CALLEE = 4;

    private record SpecKey(int calleeId, List<ParamConst> bindings) {}

    private record ParamConst(int paramIndex, Object value) {}

    private record LambdaRef(int functionId) {}

    /** Stands for an argument that is a contiguous slice. The clone keeps the parameter. */
    private static final Object CONTIGUOUS =
            new Object() {
                @Override
                public String toString() {
                    return "contig";
                }
            };

    /** What the pass knows about the whole module. */
    private record Facts(Set<Integer> captureFreeFns, Set<Integer> contiguousLocals) {}

    private record ClonePlan(int cloneFnId, BitSet droppedParams) {}

    @Override
    public String name() {
        return "ConstClone";
    }

    @Override
    public Result run(HirModule module, PassContext context) {
        // 1. Identify candidate callees and their branch-controlling bool/int or borrowed callable
        // parameters.
        Map<Integer, BitSet> candidateParams = new LinkedHashMap<>();
        Map<Integer, Integer> candidateNodeCounts = new HashMap<>();
        for (HirFunction fn : module.functions().values()) {
            if (!isEligibleCallee(fn, module)) {
                continue;
            }
            int nodes = countNodes(fn.body());
            if (nodes <= 0 || nodes > MAX_CLONE_NODES) {
                continue;
            }
            BitSet specParams = findSpecializableParams(fn);
            if (!specParams.isEmpty()) {
                candidateParams.put(fn.id(), specParams);
                candidateNodeCounts.put(fn.id(), nodes);
            }
        }
        if (candidateParams.isEmpty()) {
            return Result.unchanged(module);
        }

        // 2. Discover distinct (calleeId, constant/lambda-arg) specializations from call sites.
        boolean hasRefCandidate = hasCallableCandidate(candidateParams, module);
        Facts facts =
                new Facts(
                        hasRefCandidate ? HirCaptureFreeAnalysis.compute(module) : Set.of(),
                        hasRefCandidate ? SliceContiguity.locals(module) : Set.of());
        Map<SpecKey, Integer> discovered = new LinkedHashMap<>();
        Map<Integer, Integer> perCalleeCount = new HashMap<>();
        collectCallSites(
                module.topLevelStatements(),
                module,
                candidateParams,
                facts,
                discovered,
                perCalleeCount);
        for (HirFunction fn : module.functions().values()) {
            collectCallSites(fn.body(), module, candidateParams, facts, discovered, perCalleeCount);
        }
        if (discovered.isEmpty()) {
            return Result.unchanged(module);
        }

        // 3. Synthesize clones and keep only those that shrink HIR size or devirtualize Dynamic
        // calls.
        int[] nextVarId = {module.nextVarId()};
        int[] nextOwnerId = {module.nextOwnerId()};
        Map<Integer, HirFunction> newFns = new LinkedHashMap<>(module.functions());
        Set<String> claimedJvmNames = new HashSet<>();
        for (HirFunction fn : module.functions().values()) {
            if (fn.jvmMethodName() != null) {
                claimedJvmNames.add(fn.jvmMethodName());
            }
        }
        Map<SpecKey, ClonePlan> accepted = new LinkedHashMap<>();
        for (SpecKey key : discovered.keySet()) {
            HirFunction orig = module.function(key.calleeId());
            if (orig == null) {
                continue;
            }
            int savedVarId = nextVarId[0];
            int savedOwnerId = nextOwnerId[0];
            int cloneId = nextOwnerId[0]++;
            int[] devirtCount = {0};
            HirFunction clone =
                    synthesizeClone(
                            orig,
                            cloneId,
                            key.bindings(),
                            module,
                            claimedJvmNames,
                            nextVarId,
                            devirtCount);
            int origNodes = candidateNodeCounts.get(orig.id());
            int cloneNodes = countNodes(clone.body());
            if (cloneNodes >= origNodes && devirtCount[0] == 0) {
                nextVarId[0] = savedVarId;
                nextOwnerId[0] = savedOwnerId;
                continue;
            }
            claimedJvmNames.add(clone.jvmMethodName());
            newFns.put(cloneId, clone);
            BitSet dropped = new BitSet();
            for (ParamConst pc : key.bindings()) {
                if (pc.value() != CONTIGUOUS) {
                    dropped.set(pc.paramIndex());
                }
            }
            accepted.put(key, new ClonePlan(cloneId, dropped));
        }
        if (accepted.isEmpty()) {
            return Result.unchanged(module);
        }

        // 4. Rewrite matching DirectBabbleCall sites across top-level and all functions.
        int[] rewrites = {0};
        List<HirExpr> newTop =
                HirRewriter.rewriteList(
                        module.topLevelStatements(),
                        s -> rewriteCalls(s, module, candidateParams, facts, accepted, rewrites));
        for (Map.Entry<Integer, HirFunction> e : new LinkedHashMap<>(newFns).entrySet()) {
            HirFunction fn = e.getValue();
            List<HirExpr> nb =
                    HirRewriter.rewriteList(
                            fn.body(),
                            s ->
                                    rewriteCalls(
                                            s, module, candidateParams, facts, accepted, rewrites));
            if (nb != fn.body()) {
                newFns.put(e.getKey(), fn.withBody(nb));
            }
        }
        if (rewrites[0] == 0) {
            return Result.unchanged(module);
        }
        HirModule updated =
                module.withUpdates(
                        newTop,
                        newFns,
                        module.classes(),
                        module.interfaces(),
                        nextVarId[0],
                        nextOwnerId[0]);
        return new Result(updated, rewrites[0]);
    }

    private static boolean isEligibleCallee(HirFunction fn, HirModule module) {
        if (fn.isCompiledClassMethod()
                || fn.isInterfaceDefault()
                || fn.namespaceScope()
                || !fn.capturedVars().isEmpty()
                || fn.effectiveRestIndex() >= 0
                || fn.optionalCount() > 0
                || fn.params().isEmpty()) {
            return false;
        }
        if (fn.jvmMethodName() != null && fn.jvmMethodName().contains("$cc")) {
            return false;
        }
        return !UnboxedBorrowSpecializer.containsSelfRecursion(fn.body())
                && !UnboxedBorrowSpecializer.hasCapturedLocals(fn, module);
    }

    private static BitSet findSpecializableParams(HirFunction fn) {
        Set<Integer> assigned = new HashSet<>();
        Set<Integer> readInLiterally = new HashSet<>();
        Set<Integer> unsafeParamReads = new HashSet<>();
        Map<Integer, HirExpr> localDefs = new HashMap<>();
        for (HirExpr s : fn.body()) {
            collectAssignmentsAndDefs(s, assigned, localDefs);
            InlineSubstHelper.collectVarReadsInLiterally(s, false, readInLiterally);
            collectUnsafeParamReads(s, unsafeParamReads);
        }
        Map<Integer, Integer> paramVarToIndex = new HashMap<>();
        Map<Integer, Integer> callableVarToIndex = new HashMap<>();
        for (int i = 0; i < fn.params().size(); i++) {
            HirParam p = fn.params().get(i);
            boolean badParamWiden =
                    p.wideningRank() >= 0
                            && !InlineSubstHelper.isNoOpWidening(p.kind(), p.wideningRank());
            if (p.var() == null
                    || p.mutable()
                    || p.var().isCaptured()
                    || p.var().cell()
                    || p.samTarget() != null
                    || badParamWiden
                    || assigned.contains(p.var().id())
                    || readInLiterally.contains(p.var().id())
                    || unsafeParamReads.contains(p.var().id())) {
                continue;
            }
            if (p.kind() == PrimitiveKind.BOOL || p.kind() == PrimitiveKind.INT) {
                paramVarToIndex.put(p.var().id(), i);
            } else if (p.kind() == PrimitiveKind.NONE) {
                paramVarToIndex.put(p.var().id(), i);
                if (!p.isBorrow()) {
                    continue;
                }
                callableVarToIndex.put(p.var().id(), i);
            }
        }
        BitSet result = new BitSet();
        if (!paramVarToIndex.isEmpty()) {
            for (HirExpr s : fn.body()) {
                scanBranchConditions(s, paramVarToIndex, assigned, localDefs, result);
            }
        }
        if (!callableVarToIndex.isEmpty()) {
            for (HirExpr s : fn.body()) {
                scanDynamicCallableParams(s, callableVarToIndex, result);
            }
        }
        return result;
    }

    private static void collectUnsafeParamReads(HirExpr expr, Set<Integer> unsafeVarIds) {
        if (expr == null) {
            return;
        }
        if (expr instanceof HirExpr.VarRead vr
                && (vr.meta().checkedType() != null
                        || (vr.meta().wideningRank() >= 0
                                && !InlineSubstHelper.isNoOpWidening(
                                        vr.meta().kind(), vr.meta().wideningRank())))) {
            unsafeVarIds.add(vr.var().id());
        }
        expr.forEachChild(c -> collectUnsafeParamReads(c, unsafeVarIds));
    }

    private static void scanDynamicCallableParams(
            HirExpr expr, Map<Integer, Integer> callableVarToIndex, BitSet result) {
        if (expr == null || expr instanceof HirExpr.Literally) {
            return;
        }
        if (expr instanceof HirExpr.Call dc
                && dc.target() instanceof HirCallTarget.Dynamic dt
                && dc.meta().checkedType() == null
                && (dt.binding() == null || dt.binding().isIdentityPositional())
                && InlineSubstHelper.allPositionalArgs(dc.args())
                && dc.receiver() instanceof HirExpr.VarRead vr) {
            Integer idx = callableVarToIndex.get(vr.var().id());
            if (idx != null) {
                result.set(idx);
            }
        }
        expr.forEachChild(c -> scanDynamicCallableParams(c, callableVarToIndex, result));
    }

    private static void collectAssignmentsAndDefs(
            HirExpr expr, Set<Integer> assigned, Map<Integer, HirExpr> localDefs) {
        if (expr == null) {
            return;
        }
        if (expr instanceof HirExpr.VarAssign a && a.var() != null) {
            assigned.add(a.var().id());
        } else if (expr instanceof HirExpr.Def d && d.var() != null && d.value() != null) {
            if (localDefs.containsKey(d.var().id())) {
                assigned.add(d.var().id());
            } else {
                localDefs.put(d.var().id(), d.value());
            }
        }
        expr.forEachChild(c -> collectAssignmentsAndDefs(c, assigned, localDefs));
    }

    private static void scanBranchConditions(
            HirExpr expr,
            Map<Integer, Integer> paramVarToIndex,
            Set<Integer> assigned,
            Map<Integer, HirExpr> localDefs,
            BitSet result) {
        if (expr == null) {
            return;
        }
        if (expr instanceof HirExpr.If iff) {
            collectReferencedParams(
                    iff.cond(), paramVarToIndex, assigned, localDefs, result, new HashSet<>());
        } else if (expr instanceof HirExpr.Match m) {
            collectReferencedParams(
                    m.scrutinee(), paramVarToIndex, assigned, localDefs, result, new HashSet<>());
        }
        expr.forEachChild(
                c -> scanBranchConditions(c, paramVarToIndex, assigned, localDefs, result));
    }

    private static void collectReferencedParams(
            HirExpr expr,
            Map<Integer, Integer> paramVarToIndex,
            Set<Integer> assigned,
            Map<Integer, HirExpr> localDefs,
            BitSet result,
            Set<Integer> visitedLocals) {
        if (expr == null) {
            return;
        }
        HirVar asked = SliceContiguity.asked(expr);
        if (asked != null && paramVarToIndex.containsKey(asked.id())) {
            result.set(paramVarToIndex.get(asked.id()));
            return;
        }
        if (expr instanceof HirExpr.VarRead vr) {
            int id = vr.var().id();
            Integer idx = paramVarToIndex.get(id);
            if (idx != null && vr.var().primitiveKind() == PrimitiveKind.NONE) {
                return;
            }
            if (idx != null) {
                result.set(idx);
                return;
            }
            if (!assigned.contains(id) && visitedLocals.add(id)) {
                HirExpr defVal = localDefs.get(id);
                if (defVal != null) {
                    collectReferencedParams(
                            defVal, paramVarToIndex, assigned, localDefs, result, visitedLocals);
                }
            }
            return;
        }
        if (expr instanceof HirExpr.Unary u) {
            collectReferencedParams(
                    u.operand(), paramVarToIndex, assigned, localDefs, result, visitedLocals);
        } else if (expr instanceof HirExpr.Binary b) {
            collectReferencedParams(
                    b.left(), paramVarToIndex, assigned, localDefs, result, visitedLocals);
            collectReferencedParams(
                    b.right(), paramVarToIndex, assigned, localDefs, result, visitedLocals);
        } else if (expr instanceof HirExpr.Logic l) {
            collectReferencedParams(
                    l.left(), paramVarToIndex, assigned, localDefs, result, visitedLocals);
            collectReferencedParams(
                    l.right(), paramVarToIndex, assigned, localDefs, result, visitedLocals);
        } else if (expr instanceof HirExpr.Coerce c
                && c.op() instanceof org.babblelang.ir.hir.CoerceOp.Widen) {
            collectReferencedParams(
                    c.operand(), paramVarToIndex, assigned, localDefs, result, visitedLocals);
        }
    }

    private static boolean hasCallableCandidate(
            Map<Integer, BitSet> candidateParams, HirModule module) {
        for (Map.Entry<Integer, BitSet> e : candidateParams.entrySet()) {
            HirFunction fn = module.function(e.getKey());
            if (fn == null) {
                continue;
            }
            BitSet bs = e.getValue();
            for (int i = bs.nextSetBit(0); i >= 0; i = bs.nextSetBit(i + 1)) {
                if (fn.params().get(i).kind() == PrimitiveKind.NONE) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void collectCallSites(
            List<HirExpr> stmts,
            HirModule module,
            Map<Integer, BitSet> candidateParams,
            Facts facts,
            Map<SpecKey, Integer> discovered,
            Map<Integer, Integer> perCalleeCount) {
        for (HirExpr s : stmts) {
            scanCallSite(s, module, candidateParams, facts, discovered, perCalleeCount);
        }
    }

    private static void scanCallSite(
            HirExpr expr,
            HirModule module,
            Map<Integer, BitSet> candidateParams,
            Facts facts,
            Map<SpecKey, Integer> discovered,
            Map<Integer, Integer> perCalleeCount) {
        if (expr == null || expr instanceof HirExpr.Literally) {
            return;
        }
        if (expr instanceof HirExpr.Call c
                && c.target() instanceof HirCallTarget.DirectBabble db
                && db.targetFunctionId() >= 0) {
            SpecKey key = extractSpecKey(c, db, module, candidateParams, facts);
            if (key != null && !discovered.containsKey(key)) {
                int count = perCalleeCount.getOrDefault(key.calleeId(), 0);
                if (count < MAX_CLONES_PER_CALLEE) {
                    discovered.put(key, count);
                    perCalleeCount.put(key.calleeId(), count + 1);
                }
            }
        }
        expr.forEachChild(
                ch -> scanCallSite(ch, module, candidateParams, facts, discovered, perCalleeCount));
    }

    private static SpecKey extractSpecKey(
            HirExpr.Call c,
            HirCallTarget.DirectBabble db,
            HirModule module,
            Map<Integer, BitSet> candidateParams,
            Facts facts) {
        BitSet specParams = candidateParams.get(db.targetFunctionId());
        if (specParams == null) {
            return null;
        }
        HirFunction fn = module.function(db.targetFunctionId());
        if (fn == null
                || c.meta().checkedType() != null
                || c.args().size() != fn.params().size()
                || (db.binding() != null && !db.binding().isIdentityPositional())) {
            return null;
        }
        List<ParamConst> bindings = null;
        for (int i = specParams.nextSetBit(0); i >= 0; i = specParams.nextSetBit(i + 1)) {
            HirParam param = fn.params().get(i);
            PrimitiveKind pk = param.kind();
            HirExpr rawArg = c.argExpr(i);
            if (pk == PrimitiveKind.BOOL || pk == PrimitiveKind.INT) {
                if (rawArg instanceof HirExpr.Const k && k.meta().checkedType() == null) {
                    boolean match =
                            (pk == PrimitiveKind.BOOL && k.value() instanceof Boolean)
                                    || (pk == PrimitiveKind.INT && k.value() instanceof Integer);
                    if (match) {
                        if (bindings == null) {
                            bindings = new ArrayList<>(2);
                        }
                        bindings.add(new ParamConst(i, k.value()));
                    }
                }
            } else if (pk == PrimitiveKind.NONE
                    && param.var() != null
                    && SliceContiguity.asks(fn.body(), param.var().id())) {
                if (SliceContiguity.isContiguous(rawArg, facts.contiguousLocals())) {
                    if (bindings == null) {
                        bindings = new ArrayList<>(2);
                    }
                    bindings.add(new ParamConst(i, CONTIGUOUS));
                }
            } else if (pk == PrimitiveKind.NONE && param.isBorrow() && param.var() != null) {
                HirExpr arg = HirRewriter.unwrapTransparent(rawArg);
                if (arg instanceof HirExpr.FunctionRef fref
                        && (rawArg == arg
                                || rawArg.meta().checkedType() == null
                                || rawArg.meta().checkedType().equals(fref.meta().checkedType()))) {
                    HirFunction lambda = module.function(fref.functionId());
                    if (lambda != null
                            && facts.captureFreeFns().contains(fref.functionId())
                            && !lambda.isCompiledClassMethod()
                            && lambda.capturedVars().isEmpty()
                            && lambda.effectiveRestIndex() < 0
                            && (lambda.hasSpec() || lambda.isSpread())
                            && hasQualifyingLambdaCall(fn.body(), param.var().id(), lambda)) {
                        if (bindings == null) {
                            bindings = new ArrayList<>(2);
                        }
                        bindings.add(new ParamConst(i, new LambdaRef(fref.functionId())));
                    }
                }
            }
        }
        return bindings == null ? null : new SpecKey(db.targetFunctionId(), List.copyOf(bindings));
    }

    private static boolean hasQualifyingLambdaCall(
            List<HirExpr> stmts, int paramVarId, HirFunction lambda) {
        boolean[] found = {false};
        for (HirExpr s : stmts) {
            scanQualifyingLambdaCall(s, paramVarId, lambda, found);
            if (found[0]) {
                return true;
            }
        }
        return false;
    }

    private static void scanQualifyingLambdaCall(
            HirExpr expr, int paramVarId, HirFunction lambda, boolean[] found) {
        if (expr == null || found[0] || expr instanceof HirExpr.Literally) {
            return;
        }
        if (expr instanceof HirExpr.Call dc
                && dc.target() instanceof HirCallTarget.Dynamic dt
                && dc.meta().checkedType() == null
                && (dt.binding() == null || dt.binding().isIdentityPositional())
                && InlineSubstHelper.allPositionalArgs(dc.args())
                && dc.args().size() == lambda.params().size()
                && dc.receiver() instanceof HirExpr.VarRead vr
                && vr.var().id() == paramVarId) {
            found[0] = true;
            return;
        }
        expr.forEachChild(ch -> scanQualifyingLambdaCall(ch, paramVarId, lambda, found));
    }

    private static HirFunction synthesizeClone(
            HirFunction orig,
            int cloneId,
            List<ParamConst> bindings,
            HirModule module,
            Set<String> claimedJvmNames,
            int[] nextVarId,
            int[] devirtCount) {
        Map<Integer, Object> byIndex = new HashMap<>();
        StringBuilder suffix = new StringBuilder("$cc");
        for (int b = 0; b < bindings.size(); b++) {
            ParamConst pc = bindings.get(b);
            byIndex.put(pc.paramIndex(), pc.value());
            if (b > 0) {
                suffix.append('_');
            }
            suffix.append(pc.paramIndex()).append('_');
            if (pc.value() instanceof Integer iv && iv < 0) {
                suffix.append('m').append(-(long) iv);
            } else if (pc.value() instanceof LambdaRef lr) {
                suffix.append("fn").append(lr.functionId());
            } else {
                suffix.append(pc.value());
            }
        }
        String baseJvm =
                (orig.jvmMethodName() != null ? orig.jvmMethodName() : ("fn$" + orig.id()))
                        + suffix;
        String jvmName = claimedJvmNames.contains(baseJvm) ? (baseJvm + "$" + cloneId) : baseJvm;
        String fnName = orig.name() != null ? (orig.name() + suffix) : null;

        Map<Integer, HirVar> varMap = new HashMap<>();
        Map<Integer, HirExpr> substExprs = new HashMap<>();
        List<HirParam> newParams = new ArrayList<>();
        List<HirVar> newDeclaredVars = new ArrayList<>();
        Set<Integer> contiguous = new HashSet<>();

        EffectSet cloneEffects = orig.effects();
        for (int i = 0; i < orig.params().size(); i++) {
            HirParam p = orig.params().get(i);
            Object constVal = byIndex.get(i);
            if (constVal instanceof LambdaRef lr) {
                HirFunction lambda = module.function(lr.functionId());
                cloneEffects = combineCloneLambdaEffects(cloneEffects, lambda);
                ExprMeta baseMeta = ExprMeta.of(orig.line(), PrimitiveKind.NONE);
                ExprMeta refMeta =
                        lambda != null ? baseMeta.withEffects(lambda.effects()) : baseMeta;
                substExprs.put(p.var().id(), new HirExpr.FunctionRef(lr.functionId(), refMeta));
                continue;
            }
            if (constVal != null && constVal != CONTIGUOUS) {
                substExprs.put(
                        p.var().id(),
                        new HirExpr.Const(constVal, ExprMeta.of(orig.line(), p.kind())));
                continue;
            }
            HirVar mapped = null;
            if (p.var() != null) {
                mapped = p.var().withIdAndOwner(nextVarId[0]++, cloneId);
                varMap.put(p.var().id(), mapped);
                newDeclaredVars.add(mapped);
                if (constVal == CONTIGUOUS) {
                    contiguous.add(mapped.id());
                }
            }
            newParams.add(
                    new HirParam(
                            p.name(),
                            mapped,
                            p.kind(),
                            p.wideningRank(),
                            p.checkedType(),
                            p.memberIndex(),
                            p.defaultValue(),
                            p.samTarget(),
                            p.ownership(),
                            p.mutable(),
                            p.line(),
                            p.nominalDescriptor(),
                            p.flagSet(),
                            p.callable()));
        }

        for (HirVar v : orig.declaredVars()) {
            if (varMap.containsKey(v.id()) || substExprs.containsKey(v.id())) {
                continue;
            }
            HirVar mapped = v.withIdAndOwner(nextVarId[0]++, cloneId);
            varMap.put(v.id(), mapped);
            newDeclaredVars.add(mapped);
        }

        int origDynamic = countDynamicCalls(orig.body());
        List<HirExpr> renamedBody = new ArrayList<>(orig.body().size());
        for (HirExpr stmt : orig.body()) {
            renamedBody.add(
                    InlineSubstHelper.alphaRename(
                            stmt,
                            varMap,
                            substExprs,
                            null,
                            null,
                            null,
                            Integer.MIN_VALUE,
                            module,
                            cloneId,
                            nextVarId));
        }
        int renamedDynamic = countDynamicCalls(renamedBody);
        devirtCount[0] = Math.max(0, origDynamic - renamedDynamic);

        renamedBody.replaceAll(s -> SliceContiguity.assume(s, contiguous));
        List<HirExpr> foldedBody = foldConstBranches(renamedBody, module);
        return new HirFunction(
                cloneId,
                fnName,
                jvmName,
                -1,
                null,
                false,
                new String[0],
                newDeclaredVars,
                List.of(),
                newParams,
                newParams.size(),
                newParams.size(),
                -1,
                -1,
                orig.returnKind(),
                orig.bodyWideningRank(),
                cloneEffects,
                foldedBody,
                orig.line(),
                orig.sourceModule(),
                orig.returnNominalDescriptor(),
                false,
                -1,
                orig.lambdaOwnerJvmName(),
                orig.lambdaOwnerIsInterface());
    }

    private static EffectSet combineCloneLambdaEffects(EffectSet base, HirFunction lambda) {
        if (lambda == null) {
            return new EffectSet(
                    EnumSet.noneOf(Effect.class),
                    EnumSet.noneOf(Effect.class),
                    base.mutThis(),
                    base.borrowThis(),
                    base.explicitSharedThis(),
                    base.uniqueResult(),
                    base.explicitUniqueResult(),
                    false,
                    true,
                    false,
                    false);
        }
        EffectSet lamFx = lambda.effects();
        boolean io = base.isIO() || lamFx.isIO();
        boolean explicitVolatile = !io && (base.explicitVolatile() || lamFx.explicitVolatile());
        boolean nothrow = base.isNothrow() && lamFx.isNothrow();
        boolean hermetic = base.isHermetic() && lamFx.isHermetic() && !io;
        boolean deterministic =
                base.isDeterministic() && lamFx.isDeterministic() && !io && !explicitVolatile;
        boolean pure = base.isPure() && lamFx.isPure() && hermetic && deterministic;
        boolean threadsafe = base.isThreadsafe() && lamFx.isThreadsafe() && deterministic;
        boolean terminating = base.terminating() && lamFx.terminating();
        boolean axiomatic = base.axiomatic() && lamFx.axiomatic();
        EnumSet<Effect> nextFx = EnumSet.noneOf(Effect.class);
        if (pure) {
            nextFx.add(Effect.PURE);
        }
        if (hermetic) {
            nextFx.add(Effect.HERMETIC);
        }
        if (deterministic) {
            nextFx.add(Effect.DETERMINISTIC);
        }
        if (nothrow) {
            nextFx.add(Effect.NOTHROW);
        }
        if (threadsafe) {
            nextFx.add(Effect.THREADSAFE);
        }
        if (pure && deterministic) {
            for (Effect alg : EffectSet.ALGEBRAIC_ORDER) {
                if (base.has(alg)) {
                    nextFx.add(alg);
                }
            }
        }
        EnumSet<Effect> nextDecl = EffectSet.copySet(base.declared());
        nextDecl.retainAll(nextFx);
        return new EffectSet(
                nextFx,
                nextDecl,
                base.mutThis(),
                base.borrowThis(),
                base.explicitSharedThis(),
                base.uniqueResult(),
                base.explicitUniqueResult(),
                terminating,
                io,
                explicitVolatile,
                axiomatic);
    }

    private static List<HirExpr> foldConstBranches(List<HirExpr> stmts, HirModule module) {
        Set<Integer> assigned = new HashSet<>();
        Map<Integer, HirExpr> ignored = new HashMap<>();
        for (HirExpr s : stmts) {
            collectAssignmentsAndDefs(s, assigned, ignored);
        }
        Map<Integer, HirExpr.Const> constLocals = new HashMap<>();
        List<HirExpr> out = new ArrayList<>(stmts.size());
        for (HirExpr s : stmts) {
            out.add(foldExpr(s, module, assigned, constLocals));
        }
        return out;
    }

    private static HirExpr foldExpr(
            HirExpr expr,
            HirModule module,
            Set<Integer> assigned,
            Map<Integer, HirExpr.Const> constLocals) {
        if (expr == null || expr instanceof HirExpr.Literally) {
            return expr;
        }
        if (expr instanceof HirExpr.VarRead vr) {
            HirExpr.Const k = constLocals.get(vr.var().id());
            if (k != null
                    && vr.meta().checkedType() == null
                    && k.meta().kind() == vr.meta().kind()) {
                return vr.meta().wideningRank() >= 0
                        ? new HirExpr.Const(
                                k.value(), k.meta().withWideningRank(vr.meta().wideningRank()))
                        : new HirExpr.Const(k.value(), vr.meta());
            }
            return vr;
        }
        if (expr instanceof HirExpr.Def d) {
            HirExpr nv = foldExpr(d.value(), module, assigned, constLocals);
            if (d.var() != null
                    && !assigned.contains(d.var().id())
                    && !d.var().isCaptured()
                    && !d.var().cell()
                    && nv instanceof HirExpr.Const k
                    && k.meta().checkedType() == null
                    && (k.value() instanceof Boolean || k.value() instanceof Integer)) {
                constLocals.put(d.var().id(), k);
            }
            return nv == d.value()
                    ? d
                    : new HirExpr.Def(d.name(), d.target(), d.var(), nv, d.meta());
        }
        if (expr instanceof HirExpr.If iff) {
            HirExpr nc = foldExpr(iff.cond(), module, assigned, constLocals);
            if (nc instanceof HirExpr.Const kc) {
                boolean takeThen = Truth.test(kc.value());
                HirExpr rawChosen = takeThen ? iff.thenBranch() : iff.elseBranch();
                HirExpr foldedChosen =
                        rawChosen != null
                                ? foldExpr(rawChosen, module, assigned, new HashMap<>(constLocals))
                                : null;
                HirExpr adapted = HirConstFolder.adaptIfBranch(foldedChosen, iff.meta());
                if (adapted != null) {
                    return adapted;
                }
            }
            HirExpr nt = foldExpr(iff.thenBranch(), module, assigned, new HashMap<>(constLocals));
            HirExpr ne =
                    iff.elseBranch() != null
                            ? foldExpr(
                                    iff.elseBranch(), module, assigned, new HashMap<>(constLocals))
                            : null;
            return (nc == iff.cond() && nt == iff.thenBranch() && ne == iff.elseBranch())
                    ? iff
                    : new HirExpr.If(nc, nt, ne, iff.meta());
        }
        if (expr instanceof HirExpr.Match m) {
            HirExpr ns = foldExpr(m.scrutinee(), module, assigned, constLocals);
            HirExpr.Match rebuilt =
                    ns == m.scrutinee()
                            ? m
                            : new HirExpr.Match(
                                    ns,
                                    m.scrutineeVar(),
                                    m.arms(),
                                    m.elseArm(),
                                    m.exhaustive(),
                                    m.meta());
            if (ns instanceof HirExpr.Const kc && m.meta().checkedType() == null) {
                HirExpr folded = HirConstFolder.tryFoldConstMatch(kc, rebuilt, module);
                if (folded != null && !(folded instanceof HirExpr.Match)) {
                    return foldExpr(folded, module, assigned, new HashMap<>(constLocals));
                }
            }
            return HirRewriter.rewriteChildren(
                    rebuilt, c -> foldExpr(c, module, assigned, new HashMap<>(constLocals)));
        }
        if (expr instanceof HirExpr.While || expr instanceof HirExpr.For) {
            return HirRewriter.rewriteChildren(
                    expr, c -> foldExpr(c, module, assigned, new HashMap<>(constLocals)));
        }
        HirExpr cur =
                HirRewriter.rewriteChildren(expr, c -> foldExpr(c, module, assigned, constLocals));
        if (cur instanceof HirExpr.Unary u) {
            HirExpr f = HirConstFolder.tryFoldUnary(u);
            return f != null ? f : u;
        }
        if (cur instanceof HirExpr.Binary b) {
            HirExpr f = HirConstFolder.tryFoldBinary(b, module);
            return f != null ? f : b;
        }
        if (cur instanceof HirExpr.Logic l) {
            HirExpr f = HirConstFolder.tryFoldLogic(l);
            return f != null ? f : l;
        }
        if (cur instanceof HirExpr.Coerce c) {
            HirExpr f = HirIntrinsicFolder.tryFoldCoerce(c);
            return f != null ? f : c;
        }
        return cur;
    }

    private static HirExpr rewriteCalls(
            HirExpr expr,
            HirModule module,
            Map<Integer, BitSet> candidateParams,
            Facts facts,
            Map<SpecKey, ClonePlan> accepted,
            int[] rewrites) {
        if (expr == null || expr instanceof HirExpr.Literally) {
            return expr;
        }
        HirExpr cur =
                HirRewriter.rewriteChildren(
                        expr,
                        c -> rewriteCalls(c, module, candidateParams, facts, accepted, rewrites));
        if (!(cur instanceof HirExpr.Call c && c.target() instanceof HirCallTarget.DirectBabble db)
                || db.targetFunctionId() < 0) {
            return cur;
        }
        SpecKey key = extractSpecKey(c, db, module, candidateParams, facts);
        if (key == null) {
            return cur;
        }
        ClonePlan plan = accepted.get(key);
        if (plan == null) {
            return cur;
        }
        List<HirExpr> newArgs = new ArrayList<>(c.args().size());
        for (int i = 0; i < c.args().size(); i++) {
            if (!plan.droppedParams().get(i)) {
                newArgs.add(c.argExpr(i));
            }
        }
        rewrites[0]++;
        return HirExpr.Call.directBabble(c.receiver(), plan.cloneFnId(), newArgs, null, c.meta());
    }

    private static int countDynamicCalls(List<HirExpr> stmts) {
        int[] count = {0};
        for (HirExpr s : stmts) {
            countDynamicExpr(s, count);
        }
        return count[0];
    }

    private static void countDynamicExpr(HirExpr expr, int[] count) {
        if (expr == null) {
            return;
        }
        if (expr instanceof HirExpr.Call c && c.target() instanceof HirCallTarget.Dynamic) {
            count[0]++;
        }
        expr.forEachChild(c -> countDynamicExpr(c, count));
    }

    private static int countNodes(List<HirExpr> stmts) {
        int[] count = {0};
        for (HirExpr s : stmts) {
            countExpr(s, count);
        }
        return count[0];
    }

    private static void countExpr(HirExpr expr, int[] count) {
        if (expr == null) {
            return;
        }
        count[0]++;
        expr.forEachChild(c -> countExpr(c, count));
    }
}
