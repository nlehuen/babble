package org.babblelang.opt.hir;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.ExprMeta;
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
 * {@code -O2} bounded constant-argument function cloning pass ({@code BIP078-D4}).
 *
 * <p>When a capture-free {@link HirExpr.DirectBabbleCall} passes a constant {@code bool} or {@code
 * int} argument whose formal parameter controls an {@link HirExpr.If} or {@link HirExpr.Match}
 * inside a small/medium callee, synthesizes a specialized clone with the constant substituted and
 * dead branches pruned. Strictly bounded ({@value #MAX_CLONES_PER_CALLEE} clones per callee,
 * {@value #MAX_CLONE_NODES} max callee HIR nodes, accepted only when branch pruning strictly
 * shrinks HIR node count) and 100% semantically transparent across all backends.
 */
public final class HirConstClonePass implements HirPass {
    static final int MAX_CLONE_NODES = 600;
    static final int MAX_CLONES_PER_CALLEE = 4;

    private record SpecKey(int calleeId, List<ParamConst> bindings) {}

    private record ParamConst(int paramIndex, Object value) {}

    private record ClonePlan(int cloneFnId, BitSet droppedParams) {}

    @Override
    public String name() {
        return "ConstClone";
    }

    @Override
    public Result run(HirModule module, PassContext context) {
        // 1. Identify candidate callees and their branch-controlling bool/int parameters.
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
            BitSet branchParams = findBranchControllingParams(fn);
            if (!branchParams.isEmpty()) {
                candidateParams.put(fn.id(), branchParams);
                candidateNodeCounts.put(fn.id(), nodes);
            }
        }
        if (candidateParams.isEmpty()) {
            return Result.unchanged(module);
        }

        // 2. Discover distinct (calleeId, constant-branch-args) specializations from call sites.
        Map<SpecKey, Integer> discovered = new LinkedHashMap<>();
        Map<Integer, Integer> perCalleeCount = new HashMap<>();
        collectCallSites(
                module.topLevelStatements(), module, candidateParams, discovered, perCalleeCount);
        for (HirFunction fn : module.functions().values()) {
            collectCallSites(fn.body(), module, candidateParams, discovered, perCalleeCount);
        }
        if (discovered.isEmpty()) {
            return Result.unchanged(module);
        }

        // 3. Synthesize clones and keep only those where branch pruning strictly shrinks HIR size.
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
            HirFunction clone =
                    synthesizeClone(
                            orig, cloneId, key.bindings(), module, claimedJvmNames, nextVarId);
            int origNodes = candidateNodeCounts.get(orig.id());
            int cloneNodes = countNodes(clone.body());
            if (cloneNodes >= origNodes) {
                nextVarId[0] = savedVarId;
                nextOwnerId[0] = savedOwnerId;
                continue;
            }
            claimedJvmNames.add(clone.jvmMethodName());
            newFns.put(cloneId, clone);
            BitSet dropped = new BitSet();
            for (ParamConst pc : key.bindings()) {
                dropped.set(pc.paramIndex());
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
                        s -> rewriteCalls(s, module, candidateParams, accepted, rewrites));
        for (Map.Entry<Integer, HirFunction> e : new LinkedHashMap<>(newFns).entrySet()) {
            HirFunction fn = e.getValue();
            List<HirExpr> nb =
                    HirRewriter.rewriteList(
                            fn.body(),
                            s -> rewriteCalls(s, module, candidateParams, accepted, rewrites));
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

    private static BitSet findBranchControllingParams(HirFunction fn) {
        Set<Integer> assigned = new HashSet<>();
        Map<Integer, HirExpr> localDefs = new HashMap<>();
        for (HirExpr s : fn.body()) {
            collectAssignmentsAndDefs(s, assigned, localDefs);
        }
        Map<Integer, Integer> paramVarToIndex = new HashMap<>();
        for (int i = 0; i < fn.params().size(); i++) {
            HirParam p = fn.params().get(i);
            if (p.var() == null
                    || p.mutable()
                    || p.var().isCaptured()
                    || p.var().cell()
                    || p.samTarget() != null
                    || assigned.contains(p.var().id())) {
                continue;
            }
            if (p.kind() == PrimitiveKind.BOOL || p.kind() == PrimitiveKind.INT) {
                paramVarToIndex.put(p.var().id(), i);
            }
        }
        BitSet result = new BitSet();
        if (paramVarToIndex.isEmpty()) {
            return result;
        }
        for (HirExpr s : fn.body()) {
            scanBranchConditions(s, paramVarToIndex, assigned, localDefs, result);
        }
        return result;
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
        HirRewriter.rewriteChildren(
                expr,
                c -> {
                    collectAssignmentsAndDefs(c, assigned, localDefs);
                    return c;
                });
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
        HirRewriter.rewriteChildren(
                expr,
                c -> {
                    scanBranchConditions(c, paramVarToIndex, assigned, localDefs, result);
                    return c;
                });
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
        if (expr instanceof HirExpr.VarRead vr) {
            int id = vr.var().id();
            Integer idx = paramVarToIndex.get(id);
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
        } else if (expr instanceof HirExpr.Widen w) {
            collectReferencedParams(
                    w.operand(), paramVarToIndex, assigned, localDefs, result, visitedLocals);
        }
    }

    private static void collectCallSites(
            List<HirExpr> stmts,
            HirModule module,
            Map<Integer, BitSet> candidateParams,
            Map<SpecKey, Integer> discovered,
            Map<Integer, Integer> perCalleeCount) {
        for (HirExpr s : stmts) {
            scanCallSite(s, module, candidateParams, discovered, perCalleeCount);
        }
    }

    private static void scanCallSite(
            HirExpr expr,
            HirModule module,
            Map<Integer, BitSet> candidateParams,
            Map<SpecKey, Integer> discovered,
            Map<Integer, Integer> perCalleeCount) {
        if (expr == null || expr instanceof HirExpr.Literally) {
            return;
        }
        if (expr instanceof HirExpr.DirectBabbleCall c && c.targetFunctionId() >= 0) {
            SpecKey key = extractSpecKey(c, module, candidateParams);
            if (key != null && !discovered.containsKey(key)) {
                int count = perCalleeCount.getOrDefault(key.calleeId(), 0);
                if (count < MAX_CLONES_PER_CALLEE) {
                    discovered.put(key, count);
                    perCalleeCount.put(key.calleeId(), count + 1);
                }
            }
        }
        HirRewriter.rewriteChildren(
                expr,
                ch -> {
                    scanCallSite(ch, module, candidateParams, discovered, perCalleeCount);
                    return ch;
                });
    }

    private static SpecKey extractSpecKey(
            HirExpr.DirectBabbleCall c, HirModule module, Map<Integer, BitSet> candidateParams) {
        BitSet branchParams = candidateParams.get(c.targetFunctionId());
        if (branchParams == null) {
            return null;
        }
        HirFunction fn = module.function(c.targetFunctionId());
        if (fn == null
                || c.meta().checkedType() != null
                || c.args().size() != fn.params().size()
                || (c.binding() != null && !c.binding().isIdentityPositional())) {
            return null;
        }
        List<ParamConst> bindings = null;
        for (int i = branchParams.nextSetBit(0); i >= 0; i = branchParams.nextSetBit(i + 1)) {
            HirExpr arg = c.args().get(i);
            if (arg instanceof HirExpr.Const k && k.meta().checkedType() == null) {
                PrimitiveKind pk = fn.params().get(i).kind();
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
        }
        return bindings == null ? null : new SpecKey(c.targetFunctionId(), List.copyOf(bindings));
    }

    private static HirFunction synthesizeClone(
            HirFunction orig,
            int cloneId,
            List<ParamConst> bindings,
            HirModule module,
            Set<String> claimedJvmNames,
            int[] nextVarId) {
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

        for (int i = 0; i < orig.params().size(); i++) {
            HirParam p = orig.params().get(i);
            Object constVal = byIndex.get(i);
            if (constVal != null) {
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
                            p.nominalDescriptor()));
        }

        for (HirVar v : orig.declaredVars()) {
            if (varMap.containsKey(v.id()) || substExprs.containsKey(v.id())) {
                continue;
            }
            HirVar mapped = v.withIdAndOwner(nextVarId[0]++, cloneId);
            varMap.put(v.id(), mapped);
            newDeclaredVars.add(mapped);
        }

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
                orig.effects(),
                foldedBody,
                orig.line(),
                orig.sourceModule(),
                orig.returnNominalDescriptor(),
                false,
                -1,
                orig.lambdaOwnerJvmName(),
                orig.lambdaOwnerIsInterface());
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
        if (cur instanceof HirExpr.Widen w) {
            HirExpr f = HirConstFolder.tryFoldWiden(w);
            return f != null ? f : w;
        }
        if (cur instanceof HirExpr.Convert cv) {
            HirExpr f = HirConstFolder.tryFoldConvert(cv);
            return f != null ? f : cv;
        }
        if (cur instanceof HirExpr.ProvenConvert pv) {
            HirExpr f = HirConstFolder.tryFoldProvenConvert(pv);
            return f != null ? f : pv;
        }
        return cur;
    }

    private static HirExpr rewriteCalls(
            HirExpr expr,
            HirModule module,
            Map<Integer, BitSet> candidateParams,
            Map<SpecKey, ClonePlan> accepted,
            int[] rewrites) {
        if (expr == null || expr instanceof HirExpr.Literally) {
            return expr;
        }
        HirExpr cur =
                HirRewriter.rewriteChildren(
                        expr, c -> rewriteCalls(c, module, candidateParams, accepted, rewrites));
        if (!(cur instanceof HirExpr.DirectBabbleCall c) || c.targetFunctionId() < 0) {
            return cur;
        }
        SpecKey key = extractSpecKey(c, module, candidateParams);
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
                newArgs.add(c.args().get(i));
            }
        }
        rewrites[0]++;
        return new HirExpr.DirectBabbleCall(c.callee(), plan.cloneFnId(), newArgs, null, c.meta());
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
        HirRewriter.rewriteChildren(
                expr,
                c -> {
                    countExpr(c, count);
                    return c;
                });
    }
}
