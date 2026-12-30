package org.babblelang.opt.hir;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.VariableKind;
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

/**
 * Per-function and statement-block {@link FnSummary} effect evaluator for {@link
 * HirEffectRefinePass} ({@code BIP096-D9}, {@code BIP096-I6}).
 */
final class HirBodyEffectSummarizer {
    private HirBodyEffectSummarizer() {}

    record FnSummary(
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

    static FnSummary analyzeFunctionSummary(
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

    static Set<Integer> seedFunctionLocals(HirFunction fn) {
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

    static FnSummary analyzeStatements(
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
                            || fk == LoweringTargets.ForKind.SLICE
                            || fk == LoweringTargets.ForKind.FLAGSET
                            || ((fk == LoweringTargets.ForKind.COUNTED_RANGE
                                            || fk == LoweringTargets.ForKind.JAVA_ITERABLE)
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
                if ((fk == LoweringTargets.ForKind.ARRAY
                                || fk == LoweringTargets.ForKind.SLICE
                                || fk == LoweringTargets.ForKind.JAVA_ITERABLE)
                        && !isNonNullReceiver(f.iterable())) {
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

    static LoweringTargets.ExportedFunctionTarget externalTargetOf(HirCallTarget target) {
        return switch (target) {
            case HirCallTarget.DirectBabble db -> db.externalTarget();
            case HirCallTarget.DirectStaticMethod ds -> ds.externalTarget();
            default -> null;
        };
    }

    static boolean isNonNullReceiver(HirExpr receiver) {
        if (HirEffectAnalysis.isNonNull(receiver)) {
            return true;
        }
        return receiver instanceof HirExpr.VarRead vr
                && vr.meta().nonNull()
                && (!vr.var().mayBeUndefined() || vr.var().definitelyDefined());
    }

    static int intraModuleTargetFunctionId(HirCallTarget target, HirModule module) {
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

    static boolean hasMutParam(HirFunction fn) {
        for (HirParam p : fn.params()) {
            if (p.isMut()) {
                return true;
            }
        }
        return false;
    }
}
