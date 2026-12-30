package org.babblelang.opt.hir;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.effects.Effect;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirClass;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirInterface;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.HirEffectAnalysis;
import org.babblelang.opt.HirPass;
import org.babblelang.opt.HirRewriter;
import org.babblelang.opt.PassContext;
import org.babblelang.opt.hir.HirBodyEffectSummarizer.FnSummary;

/**
 * Bottom-up SCC-aware intra-module {@link EffectSet} refinement pass ({@code BIP096-D9}, {@code
 * BIP096-I6}).
 *
 * <p>Re-analyzes optimized HIR function bodies after {@code HirSccpPass}, {@code HirAeGraphPass},
 * {@code InlinePass}, and {@code HirDcePass} to monotonically tighten {@code nothrow}, {@code
 * pure}, {@code hermetic}, {@code deterministic}, {@code threadsafe}, and (for acyclic SCCs only)
 * {@code terminating}. Rewrites intra-module call-site metadata, refreshes {@link
 * HirExpr.Try#finallyNothrow()}, and publishes tightened effects to {@link
 * HirModule#ownExportedFunctions()} for downstream AOT modules.
 */
public final class HirEffectRefinePass implements HirPass {
    @Override
    public String name() {
        return "EffectRefine";
    }

    @Override
    public Result run(HirModule module, PassContext context) {
        if (module.functions().isEmpty() && module.topLevelStatements().isEmpty()) {
            return Result.unchanged(module);
        }
        int[] rewrites = {0};

        PreScan preScan = scanModule(module);
        List<List<Integer>> sccs = tarjanSccs(module.functions().keySet(), preScan.callGraph);

        Map<Integer, FnSummary> refinedSummaries = new HashMap<>(module.functions().size() * 2);
        Map<Integer, HirFunction> refinedFunctions = new LinkedHashMap<>(module.functions());
        boolean fnEffectsChanged = false;

        for (List<Integer> comp : sccs) {
            boolean cyclic =
                    comp.size() > 1
                            || (comp.size() == 1
                                    && preScan.callGraph
                                            .getOrDefault(comp.get(0), Set.of())
                                            .contains(comp.get(0)));
            if (!cyclic) {
                int fnId = comp.get(0);
                HirFunction fn = refinedFunctions.get(fnId);
                if (fn == null || fn.namespaceScope()) {
                    if (fn != null) {
                        refinedSummaries.put(fnId, FnSummary.fromEffectSet(fn.effects()));
                    }
                    continue;
                }
                // Fast-skip 1 (BIP096-I6): O(1) summary seed when fn is already maximally tight.
                if (isAlreadyMaxTight(fn)) {
                    refinedSummaries.put(fnId, FnSummary.fromEffectSet(fn.effects()));
                    continue;
                }
                FnSummary bodySum =
                        HirBodyEffectSummarizer.analyzeFunctionSummary(
                                fn, module, refinedSummaries);
                EffectSet tightened = tightenEffectSet(fn, fn.effects(), bodySum, false);
                refinedSummaries.put(
                        fnId,
                        FnSummary.fromEffectSetWithError(tightened, bodySum.mayThrowJavaError()));
                if (!tightened.equals(fn.effects())) {
                    refinedFunctions.put(fnId, fn.withEffects(tightened));
                    fnEffectsChanged = true;
                    rewrites[0]++;
                }
            } else {
                for (int fnId : comp) {
                    HirFunction fn = refinedFunctions.get(fnId);
                    if (fn == null) {
                        continue;
                    }
                    if (fn.namespaceScope()) {
                        refinedSummaries.put(fnId, FnSummary.fromEffectSet(fn.effects()));
                    } else {
                        boolean mutAny =
                                fn.effects().mutThis() || HirBodyEffectSummarizer.hasMutParam(fn);
                        boolean keepIO = fn.effects().isIO();
                        boolean keepVolatile = !keepIO && fn.effects().explicitVolatile();
                        refinedSummaries.put(
                                fnId,
                                new FnSummary(
                                        true,
                                        !mutAny && !keepIO && !keepVolatile,
                                        !keepIO,
                                        !keepIO && !keepVolatile,
                                        fn.effects().terminating(),
                                        fn.capturedVars().isEmpty()
                                                && !mutAny
                                                && !keepIO
                                                && !keepVolatile,
                                        false));
                    }
                }
                int maxIters = comp.size() * 6 + 2;
                for (int iter = 0; iter < maxIters; iter++) {
                    boolean changed = false;
                    for (int fnId : comp) {
                        HirFunction fn = refinedFunctions.get(fnId);
                        if (fn == null || fn.namespaceScope()) {
                            continue;
                        }
                        FnSummary bodySum =
                                HirBodyEffectSummarizer.analyzeFunctionSummary(
                                        fn, module, refinedSummaries);
                        EffectSet origFx = fn.effects();
                        FnSummary next =
                                new FnSummary(
                                        bodySum.nothrow() || origFx.isNothrow(),
                                        bodySum.pure() || origFx.isPure(),
                                        bodySum.hermetic() || origFx.isHermetic(),
                                        bodySum.deterministic() || origFx.isDeterministic(),
                                        origFx.terminating(),
                                        bodySum.threadsafe() || origFx.isThreadsafe(),
                                        !origFx.isNothrow() && bodySum.mayThrowJavaError());
                        FnSummary prev = refinedSummaries.get(fnId);
                        if (!next.equals(prev)) {
                            refinedSummaries.put(fnId, next);
                            changed = true;
                        }
                    }
                    if (!changed) {
                        break;
                    }
                }
                for (int fnId : comp) {
                    HirFunction fn = refinedFunctions.get(fnId);
                    if (fn == null || fn.namespaceScope()) {
                        continue;
                    }
                    FnSummary sum = refinedSummaries.get(fnId);
                    EffectSet tightened = tightenEffectSet(fn, fn.effects(), sum, true);
                    refinedSummaries.put(
                            fnId,
                            FnSummary.fromEffectSetWithError(tightened, sum.mayThrowJavaError()));
                    if (!tightened.equals(fn.effects())) {
                        refinedFunctions.put(fnId, fn.withEffects(tightened));
                        fnEffectsChanged = true;
                        rewrites[0]++;
                    }
                }
            }
        }

        HirModule withFns =
                fnEffectsChanged
                        ? module.withUpdates(
                                module.topLevelStatements(),
                                refinedFunctions,
                                module.classes(),
                                module.interfaces(),
                                module.nextVarId(),
                                module.nextOwnerId())
                        : module;

        // Fast-skip 3 (BIP096-I6): skip full-module rewrite traversal when no function tightened
        // and no candidate call-site or unrefined Try.finally exists anywhere in the module.
        HirModule rewritten =
                (fnEffectsChanged || preScan.hasCandidateCallOrFinally)
                        ? rewriteCallSitesAndFinally(
                                withFns, refinedSummaries, preScan.hasUnrefinedFinally, rewrites)
                        : withFns;
        HirModule published = publishExportedEffects(rewritten, rewrites);
        return rewrites[0] == 0 && published == module
                ? Result.unchanged(module)
                : new Result(published, rewrites[0]);
    }

    private static boolean isAlreadyMaxTight(HirFunction fn) {
        EffectSet orig = fn.effects();
        if (!orig.isNothrow() || !orig.terminating()) {
            return false;
        }
        if (orig.isIO()) {
            return true;
        }
        if (!orig.isHermetic()) {
            return false;
        }
        if (orig.explicitVolatile()) {
            return true;
        }
        if (!orig.isDeterministic()) {
            return false;
        }
        boolean mutAny = orig.mutThis() || HirBodyEffectSummarizer.hasMutParam(fn);
        if (!mutAny && !orig.isPure()) {
            return false;
        }
        return mutAny || !fn.capturedVars().isEmpty() || orig.isThreadsafe();
    }

    // ---------------------------------------------------------------- pre-scan, call graph & SCCs

    private record PreScan(
            Map<Integer, Set<Integer>> callGraph,
            boolean hasCandidateCallOrFinally,
            boolean hasUnrefinedFinally) {}

    private static PreScan scanModule(HirModule module) {
        Map<Integer, HirFunction> fns = module.functions();
        Map<Integer, Set<Integer>> graph = new HashMap<>(fns.size() * 2);
        boolean[] flags = {false, false}; // [0]=hasCandidateCallOrFinally, [1]=hasUnrefinedFinally

        for (HirFunction fn : fns.values()) {
            Set<Integer> edges = new LinkedHashSet<>();
            for (HirParam p : fn.params()) {
                if (p.defaultValue() != null) {
                    scanExpr(p.defaultValue(), fn.id(), fns, edges, flags);
                }
            }
            for (HirExpr stmt : fn.body()) {
                scanExpr(stmt, fn.id(), fns, edges, flags);
            }
            graph.put(fn.id(), edges);
        }
        for (HirExpr stmt : module.topLevelStatements()) {
            scanExpr(stmt, -1, fns, null, flags);
        }
        for (HirClass cls : module.classes().values()) {
            for (HirParam p : cls.params()) {
                if (p.defaultValue() != null) {
                    scanExpr(p.defaultValue(), -1, fns, null, flags);
                }
            }
            for (HirExpr stmt : cls.body()) {
                scanExpr(stmt, -1, fns, null, flags);
            }
            if (cls.staticBlock() != null) {
                for (HirExpr stmt : cls.staticBlock().body()) {
                    scanExpr(stmt, -1, fns, null, flags);
                }
            }
            if (cls.enumInfo() != null) {
                for (org.babblelang.ir.hir.HirEnumInfo.HirEnumConstant c :
                        cls.enumInfo().constants()) {
                    if (c.initExpr() != null) {
                        scanExpr(c.initExpr(), -1, fns, null, flags);
                    }
                }
            }
        }
        for (HirInterface iface : module.interfaces().values()) {
            for (HirExpr stmt : iface.body()) {
                scanExpr(stmt, -1, fns, null, flags);
            }
            if (iface.staticBlock() != null) {
                for (HirExpr stmt : iface.staticBlock().body()) {
                    scanExpr(stmt, -1, fns, null, flags);
                }
            }
        }
        return new PreScan(graph, flags[0], flags[1]);
    }

    private static void scanExpr(
            HirExpr expr,
            int callerId,
            Map<Integer, HirFunction> fns,
            Set<Integer> edges,
            boolean[] flags) {
        if (expr == null) {
            return;
        }
        switch (expr) {
            case HirExpr.Call c -> {
                switch (c.target()) {
                    case HirCallTarget.DirectBabble db -> {
                        if (db.externalTarget() == null) {
                            HirFunction target = fns.get(db.targetFunctionId());
                            if (target != null) {
                                if (edges != null) {
                                    edges.add(db.targetFunctionId());
                                }
                                if (!flags[0]
                                        && canCallTighten(c.meta().effects(), target.effects())) {
                                    flags[0] = true;
                                }
                            }
                        } else if (!flags[0]
                                && db.externalTarget().effects() != null
                                && canCallTighten(
                                        c.meta().effects(), db.externalTarget().effects())) {
                            flags[0] = true;
                        }
                    }
                    case HirCallTarget.DirectStaticMethod ds -> {
                        if (ds.externalTarget() == null) {
                            HirFunction target = fns.get(ds.targetFunctionId());
                            if (target != null) {
                                if (edges != null) {
                                    edges.add(ds.targetFunctionId());
                                }
                                if (!flags[0]
                                        && canCallTighten(c.meta().effects(), target.effects())) {
                                    flags[0] = true;
                                }
                            }
                        } else if (!flags[0]
                                && ds.externalTarget().effects() != null
                                && canCallTighten(
                                        c.meta().effects(), ds.externalTarget().effects())) {
                            flags[0] = true;
                        }
                    }
                    case HirCallTarget.DirectThisMethod dt -> {
                        if (dt.externalClassJvmName() == null) {
                            HirFunction target = fns.get(dt.targetFunctionId());
                            if (target != null) {
                                if (edges != null) {
                                    edges.add(dt.targetFunctionId());
                                }
                                if (!flags[0]
                                        && canCallTighten(c.meta().effects(), target.effects())) {
                                    flags[0] = true;
                                }
                            }
                        }
                    }
                    case HirCallTarget.SelfRecurse sr -> {
                        HirFunction target = fns.get(sr.functionId());
                        if (target != null) {
                            if (edges != null) {
                                edges.add(sr.functionId());
                            }
                            if (!flags[0] && canCallTighten(c.meta().effects(), target.effects())) {
                                flags[0] = true;
                            }
                        }
                    }
                    case HirCallTarget.OverloadDispatch od -> {
                        if (edges != null) {
                            for (HirExpr.OverloadBranch b : od.branches()) {
                                if (b.directFunctionId() >= 0
                                        && fns.containsKey(b.directFunctionId())) {
                                    edges.add(b.directFunctionId());
                                }
                            }
                        }
                    }
                    default -> {}
                }
            }
            case HirExpr.SelfTailCall st -> {
                if (edges != null && fns.containsKey(st.functionId())) {
                    edges.add(st.functionId());
                }
            }
            case HirExpr.FunctionRef fr -> {
                if (edges != null && fns.containsKey(fr.functionId())) {
                    edges.add(fr.functionId());
                }
            }
            case HirExpr.RecurseRef ignored -> {
                if (edges != null && callerId >= 0) {
                    edges.add(callerId);
                }
            }
            case HirExpr.Try t -> {
                if (t.hasFinally() && !t.finallyNothrow()) {
                    flags[0] = true;
                    flags[1] = true;
                }
            }
            default -> {}
        }
        expr.forEachChild(child -> scanExpr(child, callerId, fns, edges, flags));
    }

    private static boolean canCallTighten(EffectSet callFx, EffectSet calleeFx) {
        if (calleeFx == null) {
            return false;
        }
        if (calleeFx.isNothrow() && !callFx.isNothrow()) {
            return true;
        }
        if (calleeFx.terminating() && !callFx.terminating()) {
            return true;
        }
        if (!callFx.isIO()) {
            if (calleeFx.isHermetic() && !callFx.isHermetic()) {
                return true;
            }
            if (!callFx.explicitVolatile()) {
                if (calleeFx.isDeterministic() && !callFx.isDeterministic()) {
                    return true;
                }
                if (!callFx.mutThis()) {
                    if (calleeFx.isPure() && !callFx.isPure()) {
                        return true;
                    }
                    if (calleeFx.isThreadsafe() && !callFx.isThreadsafe()) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static List<List<Integer>> tarjanSccs(
            Set<Integer> nodes, Map<Integer, Set<Integer>> graph) {
        List<List<Integer>> sccs = new ArrayList<>();
        Map<Integer, Integer> index = new HashMap<>(nodes.size() * 2);
        Map<Integer, Integer> low = new HashMap<>(nodes.size() * 2);
        Set<Integer> onStack = new HashSet<>();
        Deque<Integer> stack = new ArrayDeque<>();
        int[] nextIdx = {0};

        for (int v : nodes) {
            if (!index.containsKey(v)) {
                tarjanVisit(v, graph, index, low, onStack, stack, nextIdx, sccs);
            }
        }
        return sccs;
    }

    private static void tarjanVisit(
            int v,
            Map<Integer, Set<Integer>> graph,
            Map<Integer, Integer> index,
            Map<Integer, Integer> low,
            Set<Integer> onStack,
            Deque<Integer> stack,
            int[] nextIdx,
            List<List<Integer>> sccs) {
        int idx = nextIdx[0]++;
        index.put(v, idx);
        low.put(v, idx);
        stack.push(v);
        onStack.add(v);

        for (int w : graph.getOrDefault(v, Set.of())) {
            if (!index.containsKey(w)) {
                tarjanVisit(w, graph, index, low, onStack, stack, nextIdx, sccs);
                low.put(v, Math.min(low.get(v), low.get(w)));
            } else if (onStack.contains(w)) {
                low.put(v, Math.min(low.get(v), index.get(w)));
            }
        }

        if (low.get(v).intValue() == index.get(v).intValue()) {
            List<Integer> comp = new ArrayList<>();
            while (true) {
                int w = stack.pop();
                onStack.remove(w);
                comp.add(w);
                if (w == v) {
                    break;
                }
            }
            sccs.add(comp);
        }
    }

    // ---------------------------------------------------------------- monotonic EffectSet
    // tightening

    private static EffectSet tightenEffectSet(
            HirFunction fn, EffectSet orig, FnSummary sum, boolean cyclic) {
        EnumSet<Effect> next = EffectSet.copySet(orig.effects());
        if (sum.nothrow()) {
            next.add(Effect.NOTHROW);
        }
        boolean keepIO = orig.isIO();
        boolean keepVolatile = !keepIO && orig.explicitVolatile();
        boolean hermetic = !keepIO && (orig.isHermetic() || sum.hermetic());
        boolean deterministic =
                !keepIO && !keepVolatile && (orig.isDeterministic() || sum.deterministic());
        if (hermetic) {
            next.add(Effect.HERMETIC);
        }
        if (deterministic) {
            next.add(Effect.DETERMINISTIC);
        }
        boolean mutThis = orig.mutThis();
        boolean anyMutParam = HirBodyEffectSummarizer.hasMutParam(fn);
        boolean pure =
                orig.isPure()
                        || (!keepIO
                                && !keepVolatile
                                && sum.pure()
                                && !mutThis
                                && !anyMutParam
                                && hermetic
                                && deterministic);
        if (pure && !mutThis && !keepIO && !keepVolatile) {
            next.add(Effect.PURE);
        }
        if (orig.isThreadsafe()
                || (!keepIO
                        && !keepVolatile
                        && sum.threadsafe()
                        && hermetic
                        && deterministic
                        && !mutThis
                        && !anyMutParam)) {
            next.add(Effect.THREADSAFE);
        }
        boolean terminating = orig.terminating() || (!cyclic && sum.terminating());
        return new EffectSet(
                next,
                orig.declared(),
                mutThis,
                orig.borrowThis(),
                orig.explicitSharedThis(),
                orig.uniqueResult(),
                orig.explicitUniqueResult(),
                terminating,
                keepIO,
                keepVolatile,
                orig.axiomatic());
    }

    private static EffectSet tightenCallSiteEffects(
            EffectSet origCallFx,
            EffectSet calleeFx,
            boolean allowNothrow,
            boolean allowPureThreadsafe) {
        if (calleeFx == null) {
            return origCallFx;
        }
        EnumSet<Effect> next = EffectSet.copySet(origCallFx.effects());
        if (allowNothrow && calleeFx.isNothrow()) {
            next.add(Effect.NOTHROW);
        }
        boolean keepIO = origCallFx.isIO();
        boolean keepVolatile = !keepIO && origCallFx.explicitVolatile();
        boolean hermetic = !keepIO && (origCallFx.isHermetic() || calleeFx.isHermetic());
        boolean deterministic =
                !keepIO
                        && !keepVolatile
                        && (origCallFx.isDeterministic() || calleeFx.isDeterministic());
        if (hermetic) {
            next.add(Effect.HERMETIC);
        }
        if (deterministic) {
            next.add(Effect.DETERMINISTIC);
        }
        boolean mutThis = origCallFx.mutThis();
        if ((origCallFx.isPure()
                        || (allowPureThreadsafe && !keepIO && !keepVolatile && calleeFx.isPure()))
                && !mutThis
                && hermetic
                && deterministic) {
            next.add(Effect.PURE);
        }
        if ((origCallFx.isThreadsafe()
                        || (allowPureThreadsafe
                                && !keepIO
                                && !keepVolatile
                                && calleeFx.isThreadsafe()))
                && hermetic
                && deterministic
                && !mutThis) {
            next.add(Effect.THREADSAFE);
        }
        boolean terminating = origCallFx.terminating() || calleeFx.terminating();
        return new EffectSet(
                next,
                origCallFx.declared(),
                mutThis,
                origCallFx.borrowThis(),
                origCallFx.explicitSharedThis(),
                origCallFx.uniqueResult(),
                origCallFx.explicitUniqueResult(),
                terminating,
                keepIO,
                keepVolatile,
                origCallFx.axiomatic());
    }

    // ---------------------------------------------------------------- call-site & Try rewrite

    private static final class LazyScopeFx {
        final HirModule module;
        final HirFunction fn;
        HirEffectAnalysis fx;

        LazyScopeFx(HirModule module, HirFunction fn) {
            this.module = module;
            this.fn = fn;
        }

        HirEffectAnalysis get() {
            if (fx == null) {
                fx =
                        fn != null
                                ? HirEffectAnalysis.forFunction(fn, module)
                                : HirEffectAnalysis.forModule(module);
            }
            return fx;
        }
    }

    private static HirModule rewriteCallSitesAndFinally(
            HirModule module,
            Map<Integer, FnSummary> sccSummaries,
            boolean moduleHasUnrefinedFinally,
            int[] rewrites) {
        return HirRewriter.rewriteModule(
                module,
                (ownerId, fnId, stmts) -> {
                    HirFunction fn = fnId >= 0 ? module.function(fnId) : null;
                    // Fast-skip 2 (BIP096-I6): allocate HirEffectAnalysis & local-scope tracking
                    // ONLY when a body actually contains a Try with !finallyNothrow().
                    boolean trackFinally =
                            moduleHasUnrefinedFinally && containsUnrefinedFinallyList(stmts);
                    LazyScopeFx lazyFx = trackFinally ? new LazyScopeFx(module, fn) : null;
                    Set<Integer> locals =
                            (trackFinally && fn != null)
                                    ? HirBodyEffectSummarizer.seedFunctionLocals(fn)
                                    : Set.of();
                    return HirRewriter.rewriteList(
                            stmts,
                            s ->
                                    rewriteExpr(
                                            s,
                                            fn,
                                            module,
                                            lazyFx,
                                            locals,
                                            trackFinally,
                                            sccSummaries,
                                            rewrites));
                },
                ex -> {
                    boolean trackFinally =
                            moduleHasUnrefinedFinally && containsUnrefinedFinally(ex);
                    LazyScopeFx lazyFx = trackFinally ? new LazyScopeFx(module, null) : null;
                    return rewriteExpr(
                            ex,
                            null,
                            module,
                            lazyFx,
                            Set.of(),
                            trackFinally,
                            sccSummaries,
                            rewrites);
                },
                module::nextVarId);
    }

    private static boolean containsUnrefinedFinallyList(List<HirExpr> stmts) {
        for (HirExpr s : stmts) {
            if (containsUnrefinedFinally(s)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsUnrefinedFinally(HirExpr expr) {
        if (expr == null) {
            return false;
        }
        if (expr instanceof HirExpr.Try t && t.hasFinally() && !t.finallyNothrow()) {
            return true;
        }
        boolean[] found = {false};
        expr.forEachChild(ch -> {
            if (!found[0] && containsUnrefinedFinally(ch)) {
                found[0] = true;
            }
        });
        return found[0];
    }

    private static HirExpr rewriteExpr(
            HirExpr expr,
            HirFunction enclosingFn,
            HirModule module,
            LazyScopeFx lazyFx,
            Set<Integer> localDeclared,
            boolean trackFinally,
            Map<Integer, FnSummary> sccSummaries,
            int[] rewrites) {
        if (expr == null) {
            return null;
        }
        Set<Integer> innerLocals = localDeclared;
        if (trackFinally) {
            if (expr instanceof HirExpr.Block b && !b.declaredVars().isEmpty()) {
                innerLocals = new HashSet<>(localDeclared);
                for (HirVar v : b.declaredVars()) {
                    if (!v.cell()) {
                        innerLocals.add(v.id());
                    }
                }
            } else if (expr instanceof HirExpr.For f) {
                if (f.loopVar() != null || !f.bodyDeclaredVars().isEmpty()) {
                    innerLocals = new HashSet<>(localDeclared);
                    if (f.loopVar() != null && !f.loopVar().cell()) {
                        innerLocals.add(f.loopVar().id());
                    }
                    for (HirVar v : f.bodyDeclaredVars()) {
                        if (v != null && !v.cell()) {
                            innerLocals.add(v.id());
                        }
                    }
                }
            } else if (expr instanceof HirExpr.Match m) {
                innerLocals = new HashSet<>(localDeclared);
                if (m.scrutineeVar() != null && !m.scrutineeVar().cell()) {
                    innerLocals.add(m.scrutineeVar().id());
                }
                for (HirExpr.MatchArm arm : m.arms()) {
                    for (HirVar bv : arm.boundVars()) {
                        if (bv != null && !bv.cell()) {
                            innerLocals.add(bv.id());
                        }
                    }
                }
                if (m.elseArm() != null && m.elseArm().var() != null && !m.elseArm().var().cell()) {
                    innerLocals.add(m.elseArm().var().id());
                }
            }
        }
        Set<Integer> childLocals = innerLocals;
        HirExpr cur =
                HirRewriter.rewriteChildren(
                        expr,
                        ch ->
                                rewriteExpr(
                                        ch,
                                        enclosingFn,
                                        module,
                                        lazyFx,
                                        childLocals,
                                        trackFinally,
                                        sccSummaries,
                                        rewrites));

        if (cur instanceof HirExpr.Call c) {
            int targetId = HirBodyEffectSummarizer.intraModuleTargetFunctionId(c.target(), module);
            if (targetId >= 0) {
                HirFunction targetFn = module.function(targetId);
                if (targetFn != null && !HirEffectAnalysis.usesCallableParameter(targetFn)) {
                    boolean hasCheck = c.meta().checkedType() != null;
                    boolean staticInitDone =
                            !(c.target() instanceof HirCallTarget.DirectStaticMethod)
                                    || (c.receiver() instanceof HirExpr.NameRead nr
                                            && nr.finalBinding()
                                            && nr.definitelyDefined());
                    boolean recvNonNull =
                            !(c.target() instanceof HirCallTarget.DirectThisMethod dt)
                                    || (HirBodyEffectSummarizer.isNonNullReceiver(c.receiver())
                                            && !HirEffectAnalysis
                                                    .isThisMethodPotentiallyUninitialized(
                                                            c, dt, enclosingFn, module));
                    EffectSet tightened =
                            tightenCallSiteEffects(
                                    c.meta().effects(),
                                    targetFn.effects(),
                                    !hasCheck && staticInitDone && recvNonNull,
                                    !HirBodyEffectSummarizer.hasMutParam(targetFn)
                                            && !targetFn.effects().mutThis());
                    if (!tightened.equals(c.meta().effects())) {
                        rewrites[0]++;
                        return c.withMeta(c.meta().withEffects(tightened));
                    }
                }
            } else {
                LoweringTargets.ExportedFunctionTarget ext =
                        HirBodyEffectSummarizer.externalTargetOf(c.target());
                if (ext != null
                        && ext.effects() != null
                        && !HirEffectAnalysis.hasCallableSignatureOrArg(ext, c.args())) {
                    boolean hasCheck = c.meta().checkedType() != null;
                    EffectSet tightened =
                            tightenCallSiteEffects(
                                    c.meta().effects(),
                                    ext.effects(),
                                    !hasCheck,
                                    !ext.hasMutParam());
                    if (!tightened.equals(c.meta().effects())) {
                        rewrites[0]++;
                        return c.withMeta(c.meta().withEffects(tightened));
                    }
                }
            }
            return cur;
        }

        if (trackFinally && cur instanceof HirExpr.Try t && t.hasFinally() && !t.finallyNothrow()) {
            FnSummary finSum =
                    HirBodyEffectSummarizer.analyzeStatements(
                            t.finallyBody(),
                            t.finallyDeclaredVars(),
                            enclosingFn,
                            module,
                            lazyFx.get(),
                            localDeclared,
                            sccSummaries);
            if (finSum.nothrow()) {
                rewrites[0]++;
                return new HirExpr.Try(
                        t.tryBody(),
                        t.tryDeclaredVars(),
                        t.tryOpensNamespaceScope(),
                        t.tryDeclaredNames(),
                        t.tryWideningRank(),
                        t.catches(),
                        t.finallyBody(),
                        t.finallyDeclaredVars(),
                        t.finallyOpensNamespaceScope(),
                        t.finallyDeclaredNames(),
                        true,
                        t.hasFinally(),
                        t.meta());
            }
        }
        return cur;
    }

    // ---------------------------------------------------------------- AOT ExportedFunctionTarget
    // publishing

    private static HirModule publishExportedEffects(HirModule module, int[] rewrites) {
        if (module.ownExportedFunctions().isEmpty()) {
            return module;
        }
        Map<String, EffectSet> byJvmMethod = new HashMap<>();
        for (HirFunction fn : module.functions().values()) {
            if (fn.jvmMethodName() != null) {
                String ownerJvm =
                        fn.lambdaOwnerJvmName() != null
                                ? fn.lambdaOwnerJvmName()
                                : module.className();
                byJvmMethod.merge(
                        ownerJvm + "#" + fn.jvmMethodName(), fn.effects(), EffectSet::intersect);
            }
        }
        Map<String, LoweringTargets.ExportedFunctionTarget> newExports = null;
        for (Map.Entry<String, LoweringTargets.ExportedFunctionTarget> e :
                module.ownExportedFunctions().entrySet()) {
            LoweringTargets.ExportedFunctionTarget t = e.getValue();
            if (!module.isOwnedExportTarget(t)) {
                continue;
            }
            HirFunction fn =
                    t.targetFunctionId() >= 0 ? module.function(t.targetFunctionId()) : null;
            EffectSet refined =
                    fn != null
                            ? fn.effects()
                            : byJvmMethod.get(t.ownerJvmName() + "#" + t.jvmMethodName());
            if (refined == null) {
                continue;
            }
            EffectSet nextFx = tightenCallSiteEffects(t.effects(), refined, true, !t.hasMutParam());
            if (!Objects.equals(t.effects(), nextFx)) {
                if (newExports == null) {
                    newExports = new LinkedHashMap<>(module.ownExportedFunctions());
                }
                newExports.put(e.getKey(), t.withEffects(nextFx));
                rewrites[0]++;
            }
        }
        return newExports != null ? module.withOwnExportedFunctions(newExports) : module;
    }
}
