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
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.effects.Effect;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFieldTarget;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.ir.hir.IrEffect;
import org.babblelang.opt.HirEffectAnalysis;
import org.babblelang.opt.HirPass;
import org.babblelang.opt.HirRewriter;
import org.babblelang.opt.PassContext;

/**
 * Bottom-up SCC-aware intra-module {@link EffectSet} refinement pass ({@code BIP096-D9}).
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

        Map<Integer, Set<Integer>> callGraph = buildCallGraph(module);
        List<List<Integer>> sccs = tarjanSccs(module.functions().keySet(), callGraph);

        Map<Integer, FnSummary> refinedSummaries = new HashMap<>(module.functions().size() * 2);
        Map<Integer, HirFunction> refinedFunctions = new LinkedHashMap<>(module.functions());
        boolean fnEffectsChanged = false;

        for (List<Integer> comp : sccs) {
            boolean cyclic =
                    comp.size() > 1
                            || (comp.size() == 1
                                    && callGraph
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
                FnSummary bodySum = analyzeFunctionSummary(fn, module, refinedSummaries);
                EffectSet tightened = tightenEffectSet(fn, fn.effects(), bodySum, false);
                refinedSummaries.put(
                        fnId,
                        FnSummary.fromEffectSetWithError(tightened, bodySum.mayThrowJavaError));
                if (!tightened.equals(fn.effects())) {
                    refinedFunctions.put(fnId, fn.withEffects(tightened));
                    fnEffectsChanged = true;
                    rewrites[0]++;
                }
            } else {
                // Optimistically seed nothrow/pure/hermetic/deterministic inside recursive SCCs,
                // while NEVER optimistically upgrading `terminating` on cyclic SCCs.
                for (int fnId : comp) {
                    HirFunction fn = refinedFunctions.get(fnId);
                    if (fn == null) {
                        continue;
                    }
                    if (fn.namespaceScope()) {
                        refinedSummaries.put(fnId, FnSummary.fromEffectSet(fn.effects()));
                    } else {
                        boolean mutAny = fn.effects().mutThis() || hasMutParam(fn);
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
                        FnSummary bodySum = analyzeFunctionSummary(fn, module, refinedSummaries);
                        EffectSet origFx = fn.effects();
                        // Cyclic SCCs keep only pre-existing terminating guarantees, while
                        // preserving any already-proven front-end guarantees on fn.
                        FnSummary next =
                                new FnSummary(
                                        bodySum.nothrow || origFx.isNothrow(),
                                        bodySum.pure || origFx.isPure(),
                                        bodySum.hermetic || origFx.isHermetic(),
                                        bodySum.deterministic || origFx.isDeterministic(),
                                        origFx.terminating(),
                                        bodySum.threadsafe || origFx.isThreadsafe(),
                                        !origFx.isNothrow() && bodySum.mayThrowJavaError);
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
                            FnSummary.fromEffectSetWithError(tightened, sum.mayThrowJavaError));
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

        HirModule rewritten = rewriteCallSitesAndFinally(withFns, refinedSummaries, rewrites);
        HirModule published = publishExportedEffects(rewritten, rewrites);
        return rewrites[0] == 0 && published == module
                ? Result.unchanged(module)
                : new Result(published, rewrites[0]);
    }

    // ---------------------------------------------------------------- call graph & Tarjan SCC

    private static Map<Integer, Set<Integer>> buildCallGraph(HirModule module) {
        Map<Integer, Set<Integer>> graph = new HashMap<>(module.functions().size() * 2);
        Map<Integer, HirFunction> fns = module.functions();
        for (HirFunction fn : fns.values()) {
            Set<Integer> edges = new LinkedHashSet<>();
            for (HirParam p : fn.params()) {
                if (p.defaultValue() != null) {
                    collectCalleeEdges(p.defaultValue(), fn.id(), fns, edges);
                }
            }
            for (HirExpr stmt : fn.body()) {
                collectCalleeEdges(stmt, fn.id(), fns, edges);
            }
            graph.put(fn.id(), edges);
        }
        return graph;
    }

    private static void collectCalleeEdges(
            HirExpr expr, int callerId, Map<Integer, HirFunction> fns, Set<Integer> edges) {
        if (expr == null) {
            return;
        }
        switch (expr) {
            case HirExpr.Call c -> {
                switch (c.target()) {
                    case HirCallTarget.DirectBabble db -> {
                        if (db.externalTarget() == null && fns.containsKey(db.targetFunctionId())) {
                            edges.add(db.targetFunctionId());
                        }
                    }
                    case HirCallTarget.DirectStaticMethod ds -> {
                        if (ds.externalTarget() == null && fns.containsKey(ds.targetFunctionId())) {
                            edges.add(ds.targetFunctionId());
                        }
                    }
                    case HirCallTarget.DirectThisMethod dt -> {
                        if (dt.externalClassJvmName() == null
                                && fns.containsKey(dt.targetFunctionId())) {
                            edges.add(dt.targetFunctionId());
                        }
                    }
                    case HirCallTarget.SelfRecurse sr -> {
                        if (fns.containsKey(sr.functionId())) {
                            edges.add(sr.functionId());
                        }
                    }
                    case HirCallTarget.OverloadDispatch od -> {
                        for (HirExpr.OverloadBranch b : od.branches()) {
                            if (b.directFunctionId() >= 0
                                    && fns.containsKey(b.directFunctionId())) {
                                edges.add(b.directFunctionId());
                            }
                        }
                    }
                    default -> {}
                }
            }
            case HirExpr.SelfTailCall st -> {
                if (fns.containsKey(st.functionId())) {
                    edges.add(st.functionId());
                }
            }
            case HirExpr.FunctionRef fr -> {
                if (fns.containsKey(fr.functionId())) {
                    edges.add(fr.functionId());
                }
            }
            case HirExpr.RecurseRef ignored -> edges.add(callerId);
            default -> {}
        }
        expr.forEachChild(child -> collectCalleeEdges(child, callerId, fns, edges));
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

    // ---------------------------------------------------------------- body effect analysis

    private record FnSummary(
            boolean nothrow,
            boolean pure,
            boolean hermetic,
            boolean deterministic,
            boolean terminating,
            boolean threadsafe,
            boolean mayThrowJavaError) {
        static final FnSummary PURE_NOTHROW_TERM =
                new FnSummary(true, true, true, true, true, true, false);

        static FnSummary fromEffectSet(EffectSet fx) {
            return fromEffectSetWithError(fx, fx != null && !fx.isNothrow());
        }

        static FnSummary fromEffectSetWithError(EffectSet fx, boolean mayThrowJavaError) {
            if (fx == null) {
                return new FnSummary(false, false, false, false, false, false, true);
            }
            return new FnSummary(
                    fx.isNothrow(),
                    fx.isPure(),
                    fx.isHermetic(),
                    fx.isDeterministic(),
                    fx.terminating(),
                    fx.isThreadsafe(),
                    !fx.isNothrow() && mayThrowJavaError);
        }

        FnSummary withNothrow(boolean nt) {
            return nt == nothrow
                    ? this
                    : new FnSummary(
                            nt,
                            pure,
                            hermetic,
                            deterministic,
                            terminating,
                            threadsafe,
                            mayThrowJavaError);
        }

        FnSummary withMayThrowJavaError(boolean err) {
            return err == mayThrowJavaError
                    ? this
                    : new FnSummary(
                            nothrow, pure, hermetic, deterministic, terminating, threadsafe, err);
        }
    }

    private static final class BodyAcc {
        boolean nothrow = true;
        boolean pure = true;
        boolean hermetic = true;
        boolean deterministic = true;
        boolean terminating = true;
        boolean threadsafe = true;
        boolean mayThrowJavaError = false;

        void combine(FnSummary s) {
            nothrow &= s.nothrow;
            pure &= s.pure;
            hermetic &= s.hermetic;
            deterministic &= s.deterministic;
            terminating &= s.terminating;
            threadsafe &= s.threadsafe;
            mayThrowJavaError |= s.mayThrowJavaError;
        }

        void combineIr(IrEffect eff, boolean ts, boolean javaErrIfThrows) {
            nothrow &= eff.nothrow();
            terminating &= eff.terminates();
            deterministic &= eff.deterministic();
            switch (eff.kind()) {
                case PURE -> {}
                case READ -> {
                    if (!(eff.alias() instanceof IrEffect.AliasClass.Frozen
                            || eff.alias() instanceof IrEffect.AliasClass.None)) {
                        pure = false;
                        threadsafe = false;
                    }
                }
                case WRITE -> {
                    pure = false;
                    threadsafe = false;
                }
                case IMPURE -> {
                    pure = false;
                    hermetic = false;
                    deterministic = false;
                    threadsafe = false;
                }
            }
            if (!ts) {
                threadsafe = false;
            }
            if (!eff.nothrow() && javaErrIfThrows) {
                mayThrowJavaError = true;
            }
        }

        FnSummary toSummary() {
            return new FnSummary(
                    nothrow,
                    pure,
                    hermetic,
                    deterministic,
                    terminating,
                    threadsafe,
                    mayThrowJavaError);
        }
    }

    private static FnSummary analyzeFunctionSummary(
            HirFunction fn, HirModule module, Map<Integer, FnSummary> sccSummaries) {
        HirEffectAnalysis fx = HirEffectAnalysis.forFunction(fn, module);
        Set<Integer> localDeclared = seedFunctionLocals(fn);
        BodyAcc acc = new BodyAcc();
        if (!fn.capturedVars().isEmpty() || fn.effects().mutThis() || hasMutParam(fn)) {
            acc.threadsafe = false;
        }
        if (fn.effects().mutThis() || hasMutParam(fn)) {
            acc.pure = false;
        }
        for (HirExpr stmt : fn.body()) {
            acc.combine(analyzeExpr(stmt, fn, module, fx, localDeclared, sccSummaries));
        }
        return acc.toSummary();
    }

    private static Set<Integer> seedFunctionLocals(HirFunction fn) {
        Set<Integer> locals = new HashSet<>();
        for (HirParam p : fn.params()) {
            if (p.var() != null && !p.var().cell()) {
                locals.add(p.var().id());
            }
        }
        for (HirVar v : fn.declaredVars()) {
            if (!v.cell()) {
                locals.add(v.id());
            }
        }
        return locals;
    }

    private static FnSummary analyzeStatements(
            List<HirExpr> stmts,
            List<HirVar> extraLocals,
            HirFunction enclosingFn,
            HirModule module,
            HirEffectAnalysis fx,
            Set<Integer> outerLocals,
            Map<Integer, FnSummary> sccSummaries) {
        Set<Integer> locals = outerLocals;
        if (extraLocals != null && !extraLocals.isEmpty()) {
            locals = new HashSet<>(outerLocals);
            for (HirVar v : extraLocals) {
                if (v != null && !v.cell()) {
                    locals.add(v.id());
                }
            }
        }
        BodyAcc acc = new BodyAcc();
        for (HirExpr s : stmts) {
            acc.combine(analyzeExpr(s, enclosingFn, module, fx, locals, sccSummaries));
        }
        return acc.toSummary();
    }

    private static FnSummary analyzeExpr(
            HirExpr expr,
            HirFunction enclosingFn,
            HirModule module,
            HirEffectAnalysis fx,
            Set<Integer> localDeclared,
            Map<Integer, FnSummary> sccSummaries) {
        if (expr == null) {
            return FnSummary.PURE_NOTHROW_TERM;
        }
        boolean hasCheck = expr.meta().checkedType() != null;
        return switch (expr) {
            case HirExpr.Const ignored ->
                    hasCheck
                            ? FnSummary.PURE_NOTHROW_TERM.withNothrow(false)
                            : FnSummary.PURE_NOTHROW_TERM;
            case HirExpr.CoreCollectionRef ignored -> FnSummary.PURE_NOTHROW_TERM;
            case HirExpr.CoreExceptionRef ignored -> FnSummary.PURE_NOTHROW_TERM;
            case HirExpr.FunctionRef ignored -> FnSummary.PURE_NOTHROW_TERM;
            case HirExpr.EnumConstRef e -> {
                FnSummary r =
                        e.receiver() != null
                                ? analyzeExpr(
                                        e.receiver(),
                                        enclosingFn,
                                        module,
                                        fx,
                                        localDeclared,
                                        sccSummaries)
                                : FnSummary.PURE_NOTHROW_TERM;
                yield hasCheck ? r.withNothrow(false) : r;
            }
            case HirExpr.ThisRef t -> {
                boolean nt =
                        t.var() != null
                                && (!t.var().mayBeUndefined() || t.var().definitelyDefined())
                                && !hasCheck;
                yield FnSummary.PURE_NOTHROW_TERM.withNothrow(nt);
            }
            case HirExpr.RecurseRef r -> {
                boolean nt =
                        r.var() != null
                                && (!r.var().mayBeUndefined() || r.var().definitelyDefined())
                                && !hasCheck;
                yield FnSummary.PURE_NOTHROW_TERM.withNothrow(nt);
            }
            case HirExpr.VarRead v -> {
                boolean nt =
                        (!v.var().mayBeUndefined() || v.var().definitelyDefined()) && !hasCheck;
                if (v.var().cell()
                        && v.var().kind() != VariableKind.THIS
                        && v.var().kind() != VariableKind.RECURSE) {
                    boolean ownLocal = localDeclared.contains(v.var().id());
                    yield new FnSummary(nt, false, true, ownLocal, true, false, false);
                }
                yield FnSummary.PURE_NOTHROW_TERM.withNothrow(nt);
            }
            case HirExpr.NameRead nr -> {
                BodyAcc acc = new BodyAcc();
                IrEffect own = fx.shallowEffectOf(nr);
                acc.combineIr(own, own.kind() == IrEffect.Kind.PURE, false);
                yield acc.toSummary();
            }
            case HirExpr.Def d -> {
                BodyAcc acc = new BodyAcc();
                if (d.value() != null) {
                    acc.combine(
                            analyzeExpr(
                                    d.value(),
                                    enclosingFn,
                                    module,
                                    fx,
                                    localDeclared,
                                    sccSummaries));
                }
                if (d.var() != null && !d.var().cell() && localDeclared.contains(d.var().id())) {
                    if (hasCheck) {
                        acc.nothrow = false;
                    }
                } else if (d.var() != null && !d.var().cell()) {
                    acc.pure = false;
                    acc.threadsafe = false;
                    if (hasCheck) {
                        acc.nothrow = false;
                    }
                } else {
                    acc.pure = false;
                    acc.hermetic = false;
                    acc.deterministic = false;
                    acc.threadsafe = false;
                    acc.nothrow = false;
                }
                yield acc.toSummary();
            }
            case HirExpr.VarAssign a -> {
                BodyAcc acc = new BodyAcc();
                acc.combine(
                        analyzeExpr(
                                a.value(), enclosingFn, module, fx, localDeclared, sccSummaries));
                boolean isLocal = !a.var().cell() && localDeclared.contains(a.var().id());
                if (isLocal && a.operator() == null) {
                    if (hasCheck) {
                        acc.nothrow = false;
                    }
                } else if (isLocal
                        && a.operator() != null
                        && a.var().primitiveKind().isNumeric()
                        && a.value().meta().kind().isNumeric()
                        && !hasCheck) {
                    if ("//".equals(a.operator())
                            || "//=".equals(a.operator())
                            || "%".equals(a.operator())
                            || "%=".equals(a.operator())
                            || "/".equals(a.operator())
                            || "/=".equals(a.operator())) {
                        acc.nothrow &= HirEffectAnalysis.isProvenNonZeroInteger(a.value());
                    }
                } else {
                    acc.combineIr(fx.shallowEffectOf(a), false, false);
                }
                yield acc.toSummary();
            }
            case HirExpr.Block b -> {
                BodyAcc acc = new BodyAcc();
                if (b.opensNamespaceScope()
                        && b.declaredVars().isEmpty()
                        && b.declaredNames().length > 0) {
                    acc.pure = false;
                    acc.hermetic = false;
                    acc.threadsafe = false;
                }
                acc.combine(
                        analyzeStatements(
                                b.statements(),
                                b.declaredVars(),
                                enclosingFn,
                                module,
                                fx,
                                localDeclared,
                                sccSummaries));
                if (hasCheck) {
                    acc.nothrow = false;
                }
                yield acc.toSummary();
            }
            case HirExpr.Return r -> {
                FnSummary v =
                        analyzeExpr(
                                r.value(), enclosingFn, module, fx, localDeclared, sccSummaries);
                yield hasCheck ? v.withNothrow(false) : v;
            }
            case HirExpr.Break br -> {
                FnSummary v =
                        br.value() != null
                                ? analyzeExpr(
                                        br.value(),
                                        enclosingFn,
                                        module,
                                        fx,
                                        localDeclared,
                                        sccSummaries)
                                : FnSummary.PURE_NOTHROW_TERM;
                yield hasCheck ? v.withNothrow(false) : v;
            }
            case HirExpr.Continue ignored ->
                    hasCheck
                            ? FnSummary.PURE_NOTHROW_TERM.withNothrow(false)
                            : FnSummary.PURE_NOTHROW_TERM;
            case HirExpr.Throw th -> {
                FnSummary v =
                        analyzeExpr(
                                th.value(), enclosingFn, module, fx, localDeclared, sccSummaries);
                yield v.withNothrow(false)
                        .withMayThrowJavaError(v.mayThrowJavaError || th.isJavaThrowable());
            }
            case HirExpr.While w -> {
                BodyAcc acc = new BodyAcc();
                acc.combine(
                        analyzeExpr(
                                w.cond(), enclosingFn, module, fx, localDeclared, sccSummaries));
                acc.combine(
                        analyzeExpr(
                                w.body(), enclosingFn, module, fx, localDeclared, sccSummaries));
                acc.terminating = false;
                if (hasCheck) {
                    acc.nothrow = false;
                }
                yield acc.toSummary();
            }
            case HirExpr.For f ->
                    analyzeFor(f, enclosingFn, module, fx, localDeclared, sccSummaries);
            case HirExpr.Try t ->
                    analyzeTry(t, enclosingFn, module, fx, localDeclared, sccSummaries);
            case HirExpr.If i -> {
                BodyAcc acc = new BodyAcc();
                acc.combine(
                        analyzeExpr(
                                i.cond(), enclosingFn, module, fx, localDeclared, sccSummaries));
                acc.combine(
                        analyzeExpr(
                                i.thenBranch(),
                                enclosingFn,
                                module,
                                fx,
                                localDeclared,
                                sccSummaries));
                if (i.elseBranch() != null) {
                    acc.combine(
                            analyzeExpr(
                                    i.elseBranch(),
                                    enclosingFn,
                                    module,
                                    fx,
                                    localDeclared,
                                    sccSummaries));
                }
                if (hasCheck) {
                    acc.nothrow = false;
                }
                yield acc.toSummary();
            }
            case HirExpr.Match m ->
                    analyzeMatch(m, enclosingFn, module, fx, localDeclared, sccSummaries);
            case HirExpr.Literally l -> {
                FnSummary inner =
                        analyzeExpr(l.body(), enclosingFn, module, fx, localDeclared, sccSummaries);
                yield hasCheck ? inner.withNothrow(false) : inner;
            }
            case HirExpr.SelfTailCall st -> {
                BodyAcc acc = new BodyAcc();
                for (HirCallArg arg : st.args()) {
                    acc.combine(
                            analyzeExpr(
                                    arg.value(),
                                    enclosingFn,
                                    module,
                                    fx,
                                    localDeclared,
                                    sccSummaries));
                }
                FnSummary callee = sccSummaries.get(st.functionId());
                if (callee != null) {
                    acc.combine(callee);
                } else {
                    acc.combineIr(IrEffect.IMPURE_THROW, false, true);
                }
                if (hasCheck) {
                    acc.nothrow = false;
                }
                yield acc.toSummary();
            }
            case HirExpr.Call c ->
                    analyzeCall(c, enclosingFn, module, fx, localDeclared, sccSummaries);
            case HirExpr.Intrinsic in -> {
                BodyAcc acc = new BodyAcc();
                if (in.receiver() != null) {
                    acc.combine(
                            analyzeExpr(
                                    in.receiver(),
                                    enclosingFn,
                                    module,
                                    fx,
                                    localDeclared,
                                    sccSummaries));
                }
                for (HirExpr a : in.args()) {
                    acc.combine(
                            analyzeExpr(a, enclosingFn, module, fx, localDeclared, sccSummaries));
                }
                IrEffect own = fx.shallowEffectOf(in);
                acc.combineIr(own, own.kind() == IrEffect.Kind.PURE, false);
                yield acc.toSummary();
            }
            case HirExpr.FieldGet g -> {
                BodyAcc acc = new BodyAcc();
                if (!(g.target() instanceof HirFieldTarget.JavaField jf
                        && jf.target().isStatic()
                        && jf.pureStaticReceiver())) {
                    acc.combine(
                            analyzeExpr(
                                    g.receiver(),
                                    enclosingFn,
                                    module,
                                    fx,
                                    localDeclared,
                                    sccSummaries));
                }
                IrEffect own = fx.shallowEffectOf(g);
                acc.combineIr(own, own.kind() == IrEffect.Kind.PURE, false);
                yield acc.toSummary();
            }
            case HirExpr.DirectNew r -> {
                BodyAcc acc = new BodyAcc();
                if (!(r.classRef() instanceof HirExpr.NameRead nr
                        && HirEffectAnalysis.isDefinitelyInitializedTopLevelBinding(
                                nr.name(), module))) {
                    acc.combine(
                            analyzeExpr(
                                    r.classRef(),
                                    enclosingFn,
                                    module,
                                    fx,
                                    localDeclared,
                                    sccSummaries));
                }
                for (HirExpr a : r.args()) {
                    acc.combine(
                            analyzeExpr(a, enclosingFn, module, fx, localDeclared, sccSummaries));
                }
                IrEffect own = fx.shallowEffectOf(r);
                boolean ts =
                        own.kind() == IrEffect.Kind.PURE
                                && ((r.plainRecord()
                                                && (r.binding() == null
                                                        || !r.binding().hasOmitted()))
                                        || r.meta().effects().isThreadsafe());
                acc.combineIr(own, ts, true);
                yield acc.toSummary();
            }
            default -> {
                BodyAcc acc = new BodyAcc();
                expr.forEachChild(child ->
                        acc.combine(
                                analyzeExpr(
                                        child,
                                        enclosingFn,
                                        module,
                                        fx,
                                        localDeclared,
                                        sccSummaries)));
                IrEffect own = fx.shallowEffectOf(expr);
                acc.combineIr(
                        own, own.kind() == IrEffect.Kind.PURE, expr instanceof HirExpr.Parallel);
                yield acc.toSummary();
            }
        };
    }

    private static FnSummary analyzeFor(
            HirExpr.For f,
            HirFunction enclosingFn,
            HirModule module,
            HirEffectAnalysis fx,
            Set<Integer> outerLocals,
            Map<Integer, FnSummary> sccSummaries) {
        BodyAcc acc = new BodyAcc();
        boolean hasCheck = f.meta().checkedType() != null;
        if (f.countedRange() != null) {
            HirExpr.CountedRangeLoop cr = f.countedRange();
            acc.combine(
                    analyzeExpr(cr.start(), enclosingFn, module, fx, outerLocals, sccSummaries));
            acc.combine(analyzeExpr(cr.end(), enclosingFn, module, fx, outerLocals, sccSummaries));
            if (cr.step() != null) {
                acc.combine(
                        analyzeExpr(cr.step(), enclosingFn, module, fx, outerLocals, sccSummaries));
                if (!HirEffectAnalysis.isProvenPositiveInteger(cr.step())) {
                    acc.nothrow = false;
                }
            }
            if (hasCheck) {
                acc.nothrow = false;
            }
        } else {
            if (f.iterable() != null) {
                acc.combine(
                        analyzeExpr(
                                f.iterable(), enclosingFn, module, fx, outerLocals, sccSummaries));
            }
            LoweringTargets.ForKind fk = f.target() != null ? f.target().kind() : null;
            boolean structuredBuiltin =
                    fk == LoweringTargets.ForKind.ARRAY
                            || fk == LoweringTargets.ForKind.FLAGSET
                            || (fk == LoweringTargets.ForKind.COUNTED_RANGE
                                    && f.meta().effects().isNothrow());
            if (!structuredBuiltin) {
                acc.nothrow = false;
                acc.terminating = false;
                EffectSet fxMeta = f.meta().effects();
                if (!fxMeta.isHermetic()) {
                    acc.hermetic = false;
                }
                if (!fxMeta.isDeterministic()) {
                    acc.deterministic = false;
                }
                if (!fxMeta.isPure()) {
                    acc.pure = false;
                    acc.threadsafe = false;
                }
                if (!fxMeta.isThreadsafe()) {
                    acc.threadsafe = false;
                }
                acc.mayThrowJavaError = true;
            } else {
                if (hasCheck || f.elemSamTarget() != null) {
                    acc.nothrow = false;
                }
                if (fk == LoweringTargets.ForKind.ARRAY && !isNonNullReceiver(f.iterable())) {
                    acc.nothrow = false;
                }
            }
        }
        Set<Integer> bodyLocals = new HashSet<>(outerLocals);
        if (f.loopVar() != null && !f.loopVar().cell()) {
            bodyLocals.add(f.loopVar().id());
        }
        for (HirVar v : f.bodyDeclaredVars()) {
            if (v != null && !v.cell()) {
                bodyLocals.add(v.id());
            }
        }
        for (HirExpr s : f.body()) {
            acc.combine(analyzeExpr(s, enclosingFn, module, fx, bodyLocals, sccSummaries));
        }
        return acc.toSummary();
    }

    private static FnSummary analyzeTry(
            HirExpr.Try t,
            HirFunction enclosingFn,
            HirModule module,
            HirEffectAnalysis fx,
            Set<Integer> outerLocals,
            Map<Integer, FnSummary> sccSummaries) {
        BodyAcc tryAcc = new BodyAcc();
        if (t.tryOpensNamespaceScope()
                && t.tryDeclaredVars().isEmpty()
                && t.tryDeclaredNames().length > 0) {
            tryAcc.pure = false;
            tryAcc.hermetic = false;
            tryAcc.threadsafe = false;
        }
        tryAcc.combine(
                analyzeStatements(
                        t.tryBody(),
                        t.tryDeclaredVars(),
                        enclosingFn,
                        module,
                        fx,
                        outerLocals,
                        sccSummaries));
        FnSummary trySum = tryAcc.toSummary();

        boolean catchesAllNonError = false;
        boolean catchesJavaThrowable = false;
        BodyAcc catchesAcc = new BodyAcc();
        for (HirExpr.HirCatch cc : t.catches()) {
            if (cc.target() == null
                    || cc.target().catchesNonErrorAny()
                    || cc.target().catchesJavaThrowable()) {
                catchesAllNonError = true;
            }
            if (cc.target() != null && cc.target().catchesJavaThrowable()) {
                catchesJavaThrowable = true;
            }
            if (cc.opensNamespaceScope()
                    && cc.declaredVars().isEmpty()
                    && cc.declaredNames().length > 0) {
                catchesAcc.pure = false;
                catchesAcc.hermetic = false;
                catchesAcc.threadsafe = false;
            }
            Set<Integer> catchLocals = new HashSet<>(outerLocals);
            if (cc.var() != null && !cc.var().cell()) {
                catchLocals.add(cc.var().id());
            }
            catchesAcc.combine(
                    analyzeStatements(
                            cc.body(),
                            cc.declaredVars(),
                            enclosingFn,
                            module,
                            fx,
                            catchLocals,
                            sccSummaries));
        }
        FnSummary catchesSum = catchesAcc.toSummary();

        BodyAcc finAcc = new BodyAcc();
        if (t.hasFinally()) {
            if (t.finallyOpensNamespaceScope()
                    && t.finallyDeclaredVars().isEmpty()
                    && t.finallyDeclaredNames().length > 0) {
                finAcc.pure = false;
                finAcc.hermetic = false;
                finAcc.threadsafe = false;
            }
            finAcc.combine(
                    analyzeStatements(
                            t.finallyBody(),
                            t.finallyDeclaredVars(),
                            enclosingFn,
                            module,
                            fx,
                            outerLocals,
                            sccSummaries));
        }
        FnSummary finSum = finAcc.toSummary();

        boolean tryCaught =
                trySum.nothrow
                        || catchesJavaThrowable
                        || (catchesAllNonError && !trySum.mayThrowJavaError);
        boolean restoredNothrow =
                tryCaught && catchesSum.nothrow && finSum.nothrow && t.meta().checkedType() == null;
        boolean residualJavaErr =
                (!catchesJavaThrowable && !tryCaught && trySum.mayThrowJavaError)
                        || catchesSum.mayThrowJavaError
                        || finSum.mayThrowJavaError;

        return new FnSummary(
                restoredNothrow,
                trySum.pure && catchesSum.pure && finSum.pure,
                trySum.hermetic && catchesSum.hermetic && finSum.hermetic,
                trySum.deterministic && catchesSum.deterministic && finSum.deterministic,
                trySum.terminating && catchesSum.terminating && finSum.terminating,
                trySum.threadsafe && catchesSum.threadsafe && finSum.threadsafe,
                residualJavaErr);
    }

    private static FnSummary analyzeMatch(
            HirExpr.Match m,
            HirFunction enclosingFn,
            HirModule module,
            HirEffectAnalysis fx,
            Set<Integer> outerLocals,
            Map<Integer, FnSummary> sccSummaries) {
        BodyAcc acc = new BodyAcc();
        acc.combine(analyzeExpr(m.scrutinee(), enclosingFn, module, fx, outerLocals, sccSummaries));
        IrEffect shallow = fx.shallowEffectOf(m);
        acc.combineIr(shallow, true, false);
        Set<Integer> matchLocals = new HashSet<>(outerLocals);
        if (m.scrutineeVar() != null && !m.scrutineeVar().cell()) {
            matchLocals.add(m.scrutineeVar().id());
        }
        for (HirExpr.MatchArm arm : m.arms()) {
            arm.pattern()
                    .forEachChild(ch ->
                            acc.combine(
                                    analyzeExpr(
                                            ch,
                                            enclosingFn,
                                            module,
                                            fx,
                                            matchLocals,
                                            sccSummaries)));
            if (arm.guard() != null) {
                acc.combine(
                        analyzeExpr(
                                arm.guard(), enclosingFn, module, fx, matchLocals, sccSummaries));
            }
            acc.combine(
                    analyzeStatements(
                            List.of(arm.body()),
                            arm.boundVars(),
                            enclosingFn,
                            module,
                            fx,
                            matchLocals,
                            sccSummaries));
        }
        if (m.elseArm() != null) {
            List<HirVar> elseVars =
                    m.elseArm().var() != null ? List.of(m.elseArm().var()) : List.of();
            acc.combine(
                    analyzeStatements(
                            List.of(m.elseArm().body()),
                            elseVars,
                            enclosingFn,
                            module,
                            fx,
                            matchLocals,
                            sccSummaries));
        }
        return acc.toSummary();
    }

    private static FnSummary analyzeCall(
            HirExpr.Call c,
            HirFunction enclosingFn,
            HirModule module,
            HirEffectAnalysis fx,
            Set<Integer> localDeclared,
            Map<Integer, FnSummary> sccSummaries) {
        BodyAcc acc = new BodyAcc();
        boolean hasCheck = c.meta().checkedType() != null;

        switch (c.target()) {
            case HirCallTarget.JavaMethod jm -> {
                if (!jm.target().isStatic() || !jm.pureStaticReceiver()) {
                    acc.combine(
                            analyzeExpr(
                                    c.receiver(),
                                    enclosingFn,
                                    module,
                                    fx,
                                    localDeclared,
                                    sccSummaries));
                }
            }
            case HirCallTarget.JavaConstructor jc -> {
                if (!jc.pureStaticCallee() && c.receiver() != null) {
                    acc.combine(
                            analyzeExpr(
                                    c.receiver(),
                                    enclosingFn,
                                    module,
                                    fx,
                                    localDeclared,
                                    sccSummaries));
                }
            }
            case HirCallTarget.DirectBabble db -> {
                if (db.externalTarget() != null
                        && db.externalTarget().overloadAltIndex() >= 0
                        && c.receiver() instanceof HirExpr.OverloadSelect os
                        && os.exactSet()
                        && os.set() instanceof HirExpr.FieldGet fg
                        && fg.target() instanceof HirFieldTarget.ModuleExport meg
                        && meg.target().definitelyInitialized()) {
                    acc.combine(
                            analyzeExpr(
                                    fg.receiver(),
                                    enclosingFn,
                                    module,
                                    fx,
                                    localDeclared,
                                    sccSummaries));
                } else if (!(c.receiver() instanceof HirExpr.NameRead nr
                        && HirEffectAnalysis.isDefinitelyInitializedTopLevelFn(
                                nr.name(), module))) {
                    acc.combine(
                            analyzeExpr(
                                    c.receiver(),
                                    enclosingFn,
                                    module,
                                    fx,
                                    localDeclared,
                                    sccSummaries));
                }
            }
            default -> {
                if (c.receiver() != null) {
                    acc.combine(
                            analyzeExpr(
                                    c.receiver(),
                                    enclosingFn,
                                    module,
                                    fx,
                                    localDeclared,
                                    sccSummaries));
                }
            }
        }
        for (HirCallArg arg : c.args()) {
            acc.combine(
                    analyzeExpr(arg.value(), enclosingFn, module, fx, localDeclared, sccSummaries));
        }

        int intraId = intraModuleTargetFunctionId(c.target(), module);
        if (intraId >= 0) {
            HirFunction targetFn = module.function(intraId);
            FnSummary calleeSum = sccSummaries.get(intraId);
            if (targetFn != null
                    && calleeSum != null
                    && !HirEffectAnalysis.usesCallableParameter(targetFn)) {
                boolean staticInitDone = true;
                if (c.target() instanceof HirCallTarget.DirectStaticMethod) {
                    staticInitDone =
                            c.receiver() instanceof HirExpr.NameRead nr
                                    && nr.finalBinding()
                                    && nr.definitelyDefined();
                } else if (c.target() instanceof HirCallTarget.DirectThisMethod dt) {
                    staticInitDone =
                            isNonNullReceiver(c.receiver())
                                    && !HirEffectAnalysis.isThisMethodPotentiallyUninitialized(
                                            c, dt, enclosingFn, module);
                }
                acc.combine(calleeSum);
                if (hasCheck || !staticInitDone) {
                    acc.nothrow = false;
                }
                if (hasMutParam(targetFn) || targetFn.effects().mutThis()) {
                    acc.pure = false;
                    acc.threadsafe = false;
                }
                return acc.toSummary();
            }
        }

        IrEffect own = fx.shallowEffectOf(c);
        boolean ts = c.meta().effects().isThreadsafe();
        LoweringTargets.ExportedFunctionTarget ext = externalTargetOf(c.target());
        if (ext != null
                && ext.effects() != null
                && !HirEffectAnalysis.hasCallableSignatureOrArg(ext, c.args())) {
            ts |= ext.effects().isThreadsafe();
        }
        boolean mayJavaErr =
                !(c.target() instanceof HirCallTarget.CoreCollection
                        || c.target() instanceof HirCallTarget.CoreMethod);
        acc.combineIr(own, ts, mayJavaErr);
        return acc.toSummary();
    }

    private static LoweringTargets.ExportedFunctionTarget externalTargetOf(HirCallTarget target) {
        return switch (target) {
            case HirCallTarget.DirectBabble db -> db.externalTarget();
            case HirCallTarget.DirectStaticMethod ds -> ds.externalTarget();
            default -> null;
        };
    }

    private static boolean isNonNullReceiver(HirExpr receiver) {
        if (HirEffectAnalysis.isNonNull(receiver)) {
            return true;
        }
        return receiver instanceof HirExpr.VarRead vr
                && (!vr.var().mayBeUndefined() || vr.var().definitelyDefined());
    }

    private static int intraModuleTargetFunctionId(HirCallTarget target, HirModule module) {
        return switch (target) {
            case HirCallTarget.DirectBabble db ->
                    db.externalTarget() == null
                                    && module.functions().containsKey(db.targetFunctionId())
                            ? db.targetFunctionId()
                            : -1;
            case HirCallTarget.DirectStaticMethod ds ->
                    ds.externalTarget() == null
                                    && module.functions().containsKey(ds.targetFunctionId())
                            ? ds.targetFunctionId()
                            : -1;
            case HirCallTarget.DirectThisMethod dt ->
                    dt.externalClassJvmName() == null
                                    && module.functions().containsKey(dt.targetFunctionId())
                            ? dt.targetFunctionId()
                            : -1;
            case HirCallTarget.SelfRecurse sr ->
                    module.functions().containsKey(sr.functionId()) ? sr.functionId() : -1;
            default -> -1;
        };
    }

    private static boolean hasMutParam(HirFunction fn) {
        for (HirParam p : fn.params()) {
            if (p.isMut()) {
                return true;
            }
        }
        return false;
    }

    // ---------------------------------------------------------------- monotonic EffectSet
    // tightening

    private static EffectSet tightenEffectSet(
            HirFunction fn, EffectSet orig, FnSummary sum, boolean cyclic) {
        EnumSet<Effect> next = EffectSet.copySet(orig.effects());
        if (sum.nothrow) {
            next.add(Effect.NOTHROW);
        }
        boolean keepIO = orig.isIO();
        boolean keepVolatile = !keepIO && orig.explicitVolatile();
        boolean hermetic = !keepIO && (orig.isHermetic() || sum.hermetic);
        boolean deterministic =
                !keepIO && !keepVolatile && (orig.isDeterministic() || sum.deterministic);
        if (hermetic) {
            next.add(Effect.HERMETIC);
        }
        if (deterministic) {
            next.add(Effect.DETERMINISTIC);
        }
        boolean mutThis = orig.mutThis();
        boolean anyMutParam = hasMutParam(fn);
        boolean pure =
                orig.isPure()
                        || (!keepIO
                                && !keepVolatile
                                && sum.pure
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
                        && sum.threadsafe
                        && hermetic
                        && deterministic
                        && !mutThis
                        && !anyMutParam)) {
            next.add(Effect.THREADSAFE);
        }
        boolean terminating = orig.terminating() || (!cyclic && sum.terminating);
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

    private static HirModule rewriteCallSitesAndFinally(
            HirModule module, Map<Integer, FnSummary> sccSummaries, int[] rewrites) {
        return HirRewriter.rewriteModule(
                module,
                (ownerId, fnId, stmts) -> {
                    HirFunction fn = fnId >= 0 ? module.function(fnId) : null;
                    HirEffectAnalysis fx =
                            fn != null
                                    ? HirEffectAnalysis.forFunction(fn, module)
                                    : HirEffectAnalysis.forModule(module);
                    Set<Integer> locals = fn != null ? seedFunctionLocals(fn) : Set.of();
                    return HirRewriter.rewriteList(
                            stmts,
                            s -> rewriteExpr(s, fn, module, fx, locals, sccSummaries, rewrites));
                },
                ex -> {
                    HirEffectAnalysis fx = HirEffectAnalysis.forModule(module);
                    return rewriteExpr(ex, null, module, fx, Set.of(), sccSummaries, rewrites);
                },
                module::nextVarId);
    }

    private static HirExpr rewriteExpr(
            HirExpr expr,
            HirFunction enclosingFn,
            HirModule module,
            HirEffectAnalysis fx,
            Set<Integer> localDeclared,
            Map<Integer, FnSummary> sccSummaries,
            int[] rewrites) {
        if (expr == null) {
            return null;
        }
        Set<Integer> innerLocals = localDeclared;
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
        Set<Integer> childLocals = innerLocals;
        HirExpr cur =
                HirRewriter.rewriteChildren(
                        expr,
                        ch ->
                                rewriteExpr(
                                        ch,
                                        enclosingFn,
                                        module,
                                        fx,
                                        childLocals,
                                        sccSummaries,
                                        rewrites));

        if (cur instanceof HirExpr.Call c) {
            int targetId = intraModuleTargetFunctionId(c.target(), module);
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
                                    || (isNonNullReceiver(c.receiver())
                                            && !HirEffectAnalysis
                                                    .isThisMethodPotentiallyUninitialized(
                                                            c, dt, enclosingFn, module));
                    EffectSet tightened =
                            tightenCallSiteEffects(
                                    c.meta().effects(),
                                    targetFn.effects(),
                                    !hasCheck && staticInitDone && recvNonNull,
                                    !hasMutParam(targetFn) && !targetFn.effects().mutThis());
                    if (!tightened.equals(c.meta().effects())) {
                        rewrites[0]++;
                        return c.withMeta(c.meta().withEffects(tightened));
                    }
                }
            } else {
                LoweringTargets.ExportedFunctionTarget ext = externalTargetOf(c.target());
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

        if (cur instanceof HirExpr.Try t && t.hasFinally() && !t.finallyNothrow()) {
            FnSummary finSum =
                    analyzeStatements(
                            t.finallyBody(),
                            t.finallyDeclaredVars(),
                            enclosingFn,
                            module,
                            fx,
                            localDeclared,
                            sccSummaries);
            if (finSum.nothrow) {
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
