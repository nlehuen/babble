package org.babblelang.opt.hir;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirPattern;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.HirPass;
import org.babblelang.opt.HirPurity;
import org.babblelang.opt.HirRewriter;
import org.babblelang.opt.PassContext;
import org.babblelang.runtime.jvm.Truth;

/**
 * Unified constant folding, single-assignment constant propagation, constant branch/loop pruning,
 * whitelisted pure-JDK folding, and E-graph algebraic simplification pass ({@code BIP027-D1},
 * {@code BIP027-D4}; merges former {@code ConstFoldPass} and {@code AlgebraicSimplifyPass}).
 *
 * <p>Delegates deterministic constant/range/JDK folding to {@link HirConstFolder} and
 * expression-local {@link org.babblelang.ir.egraph.AeGraph} simplification to {@link
 * HirENodeSupport} ({@code BIP057-D2}). Strictly enforces IEEE-754 floating-point semantics via
 * {@link org.babblelang.ir.egraph.AlgebraicRules#optimizerRules()}.
 */
public final class HirEGraphSimplifyPass implements HirPass {
    @Override
    public String name() {
        return "HirEGraphSimplify";
    }

    @Override
    public Result run(HirModule module, PassContext context) {
        int[] rewrites = {0};
        boolean verify =
                (context != null && context.verify()) || Boolean.getBoolean("babble.verify");
        int optLevel = context != null ? context.optLevel() : 1;
        ModuleConstFolder.LocalConstScope localConstDefs =
                CrossModuleInlineExporter.collectUnshadowedLocalConstDefs(module);
        HirModule updated =
                HirRewriter.rewriteModule(
                        module,
                        (ownerId, fnId, stmts) -> {
                            List<HirExpr> out =
                                    simplifyBody(
                                            stmts,
                                            localConstDefs.forBody(ownerId, fnId),
                                            module,
                                            optLevel,
                                            verify,
                                            rewrites);
                            return (ownerId == 0 && fnId == -1)
                                    ? ModuleConstFolder.refreshIfChanged(
                                            module, stmts, out, localConstDefs)
                                    : out;
                        },
                        expr ->
                                simplifyExpr(
                                        expr,
                                        Map.of(),
                                        Set.of(),
                                        localConstDefs,
                                        module,
                                        optLevel,
                                        verify,
                                        rewrites),
                        module::nextVarId);
        return updated == module ? Result.unchanged(module) : new Result(updated, rewrites[0]);
    }

    private List<HirExpr> simplifyBody(
            List<HirExpr> stmts,
            ModuleConstFolder.LocalConstScope localConstDefs,
            HirModule module,
            int optLevel,
            boolean verify,
            int[] rewrites) {
        Set<Integer> assigned = new HashSet<>();
        for (HirExpr s : stmts) {
            collectAssignedVars(s, assigned);
        }
        return simplifyStatements(
                stmts,
                new HashMap<>(),
                assigned,
                localConstDefs,
                module,
                optLevel,
                verify,
                rewrites);
    }

    private List<HirExpr> simplifyStatements(
            List<HirExpr> stmts,
            Map<Integer, HirExpr> env,
            Set<Integer> assigned,
            ModuleConstFolder.LocalConstScope localConstDefs,
            HirModule module,
            int optLevel,
            boolean verify,
            int[] rewrites) {
        List<HirExpr> copy = null;
        for (int i = 0; i < stmts.size(); i++) {
            HirExpr old = stmts.get(i);
            HirExpr nw =
                    simplifyExpr(
                            old, env, assigned, localConstDefs, module, optLevel, verify, rewrites);
            if (nw != old) {
                if (copy == null) {
                    copy = new ArrayList<>(stmts);
                }
                copy.set(i, nw);
            }
            if (nw instanceof HirExpr.Def d
                    && d.var() != null
                    && !d.var().isCaptured()
                    && !assigned.contains(d.var().id())) {
                if (d.value() instanceof HirExpr.Const c) {
                    HirExpr.Const bound =
                            HirConstFolder.coerceConstForVar(c, d.var(), d.meta().wideningRank());
                    if (bound != null) {
                        env.put(d.var().id(), bound);
                    }
                } else if (d.value() instanceof HirExpr.EnumConstRef ecr
                        && d.var().primitiveKind() == PrimitiveKind.NONE
                        && HirEnumOpt.isPureEnumRef(ecr, module)) {
                    env.put(d.var().id(), ecr);
                }
            }
        }
        return copy != null ? copy : stmts;
    }

    private HirExpr simplifyExpr(
            HirExpr expr,
            Map<Integer, HirExpr> env,
            Set<Integer> assigned,
            ModuleConstFolder.LocalConstScope localConstDefs,
            HirModule module,
            int optLevel,
            boolean verify,
            int[] rewrites) {
        if (expr == null) {
            return null;
        }
        if (expr instanceof HirExpr.Literally) {
            return expr; // BIP048-D5, D6: its body keeps its -O0 HIR, outer constants stay out
        }
        if (expr instanceof HirExpr.Block b) {
            Map<Integer, HirExpr> innerEnv = new HashMap<>(env);
            List<HirExpr> ns =
                    simplifyStatements(
                            b.statements(),
                            innerEnv,
                            assigned,
                            localConstDefs,
                            module,
                            optLevel,
                            verify,
                            rewrites);
            HirExpr.Block nb =
                    ns == b.statements()
                            ? b
                            : new HirExpr.Block(
                                    ns,
                                    b.opensNamespaceScope(),
                                    b.declaredNames(),
                                    b.declaredVars(),
                                    b.innerWideningRank(),
                                    b.meta());
            if (nb.isTransparentSingleExpr() && nb.statements().get(0) instanceof HirExpr.Const c) {
                rewrites[0]++;
                return c;
            }
            return nb;
        }
        if (expr instanceof HirExpr.If i) {
            HirExpr nc =
                    simplifyExpr(
                            i.cond(),
                            env,
                            assigned,
                            localConstDefs,
                            module,
                            optLevel,
                            verify,
                            rewrites);
            HirExpr nt =
                    simplifyExpr(
                            i.thenBranch(),
                            new HashMap<>(env),
                            assigned,
                            localConstDefs,
                            module,
                            optLevel,
                            verify,
                            rewrites);
            HirExpr ne =
                    i.elseBranch() != null
                            ? simplifyExpr(
                                    i.elseBranch(),
                                    new HashMap<>(env),
                                    assigned,
                                    localConstDefs,
                                    module,
                                    optLevel,
                                    verify,
                                    rewrites)
                            : null;
            HirExpr.If rebuilt =
                    (nc == i.cond() && nt == i.thenBranch() && ne == i.elseBranch())
                            ? i
                            : new HirExpr.If(nc, nt, ne, i.meta());
            HirExpr pruned = HirConstFolder.tryPruneIf(rebuilt);
            if (pruned != null) {
                rewrites[0]++;
                return pruned;
            }
            return rebuilt;
        }
        if (expr instanceof HirExpr.Match m) {
            return simplifyMatch(
                    m, env, assigned, localConstDefs, module, optLevel, verify, rewrites);
        }
        if (expr instanceof HirExpr.Try t) {
            List<HirExpr> ntb =
                    simplifyStatements(
                            t.tryBody(),
                            new HashMap<>(env),
                            assigned,
                            localConstDefs,
                            module,
                            optLevel,
                            verify,
                            rewrites);
            List<HirExpr.HirCatch> ncs = null;
            for (int idx = 0; idx < t.catches().size(); idx++) {
                HirExpr.HirCatch cc = t.catches().get(idx);
                List<HirExpr> ncb =
                        simplifyStatements(
                                cc.body(),
                                new HashMap<>(env),
                                assigned,
                                localConstDefs,
                                module,
                                optLevel,
                                verify,
                                rewrites);
                if (ncb != cc.body()) {
                    if (ncs == null) {
                        ncs = new ArrayList<>(t.catches());
                    }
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
            List<HirExpr> nfb =
                    simplifyStatements(
                            t.finallyBody(),
                            new HashMap<>(env),
                            assigned,
                            localConstDefs,
                            module,
                            optLevel,
                            verify,
                            rewrites);
            return (ntb == t.tryBody() && ncs == null && nfb == t.finallyBody())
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
        }
        if (expr instanceof HirExpr.While w) {
            HirExpr nc =
                    simplifyExpr(
                            w.cond(),
                            env,
                            assigned,
                            localConstDefs,
                            module,
                            optLevel,
                            verify,
                            rewrites);
            if (nc instanceof HirExpr.Const c && !Truth.test(c.value())) {
                rewrites[0]++;
                return new HirExpr.Const(
                        null, w.meta().withKind(PrimitiveKind.NONE).withWideningRank(-1));
            }
            HirExpr nb =
                    simplifyExpr(
                            w.body(),
                            new HashMap<>(env),
                            assigned,
                            localConstDefs,
                            module,
                            optLevel,
                            verify,
                            rewrites);
            return (nc == w.cond() && nb == w.body()) ? w : new HirExpr.While(nc, nb, w.meta());
        }
        if (expr instanceof HirExpr.For f) {
            HirExpr ni =
                    f.iterable() != null
                            ? simplifyExpr(
                                    f.iterable(),
                                    env,
                                    assigned,
                                    localConstDefs,
                                    module,
                                    optLevel,
                                    verify,
                                    rewrites)
                            : null;
            HirExpr.CountedRangeLoop cr = f.countedRange();
            HirExpr.CountedRangeLoop ncr = cr;
            if (cr != null) {
                HirExpr ns =
                        simplifyExpr(
                                cr.start(),
                                env,
                                assigned,
                                localConstDefs,
                                module,
                                optLevel,
                                verify,
                                rewrites);
                HirExpr ne =
                        simplifyExpr(
                                cr.end(),
                                env,
                                assigned,
                                localConstDefs,
                                module,
                                optLevel,
                                verify,
                                rewrites);
                HirExpr nk =
                        cr.step() != null
                                ? simplifyExpr(
                                        cr.step(),
                                        env,
                                        assigned,
                                        localConstDefs,
                                        module,
                                        optLevel,
                                        verify,
                                        rewrites)
                                : null;
                if (ns != cr.start() || ne != cr.end() || nk != cr.step()) {
                    ncr =
                            new HirExpr.CountedRangeLoop(
                                    ns, ne, nk, cr.inclusive(), cr.descending(), cr.elemKind());
                }
            }
            List<HirExpr> nb =
                    simplifyStatements(
                            f.body(),
                            new HashMap<>(env),
                            assigned,
                            localConstDefs,
                            module,
                            optLevel,
                            verify,
                            rewrites);
            return (ni == f.iterable() && ncr == cr && nb == f.body())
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
        }

        // Propagate known non-reassigned constant local variables
        if (expr instanceof HirExpr.VarRead v) {
            HirExpr bound = env.get(v.var().id());
            if (bound instanceof HirExpr.Const c
                    && v.meta().checkedType() == null
                    && (!v.var().mayBeUndefined() || v.var().definitelyDefined())
                    && c.meta().kind() == v.var().primitiveKind()
                    && c.meta().kind() == v.meta().kind()) {
                HirExpr.Const folded =
                        HirConstFolder.applyWidening(c.value(), c.meta().kind(), v.meta());
                if (folded != null) {
                    rewrites[0]++;
                    return folded;
                }
            } else if (bound instanceof HirExpr.EnumConstRef ecr
                    && v.meta().checkedType() == null
                    && v.meta().kind() == PrimitiveKind.NONE
                    && v.meta().wideningRank() < 0
                    && (!v.var().mayBeUndefined() || v.var().definitelyDefined())) {
                rewrites[0]++;
                return new HirExpr.EnumConstRef(
                        null,
                        ecr.classId(),
                        ecr.externalEnumJvmName(),
                        ecr.typeId(),
                        ecr.enumName(),
                        ecr.constantName(),
                        ecr.ordinal(),
                        v.meta());
            }
            return v;
        }

        if (expr instanceof HirExpr.NameRead nr) {
            HirExpr folded = ModuleConstFolder.tryFoldLocalNameRead(nr, localConstDefs, module);
            if (folded != null) {
                rewrites[0]++;
                return folded;
            }
            return nr;
        }

        // Rewrite children bottom-up
        HirExpr cur =
                HirRewriter.rewriteChildren(
                        expr,
                        child ->
                                simplifyExpr(
                                        child,
                                        env,
                                        assigned,
                                        localConstDefs,
                                        module,
                                        optLevel,
                                        verify,
                                        rewrites));

        // Constant-propagate immutable exports from non-cyclic modules
        if (cur instanceof HirExpr.ModuleExportGet meg) {
            HirExpr folded = ModuleConstFolder.tryFoldModuleExportGet(meg, module, optLevel);
            if (folded != null) {
                rewrites[0]++;
                return folded;
            }
        }

        // Canonicalize Const with pending wideningRank
        if (cur instanceof HirExpr.Const c && c.meta().wideningRank() >= 0) {
            HirExpr.Const widened =
                    HirConstFolder.applyWidening(c.value(), c.meta().kind(), c.meta());
            if (widened != null) {
                rewrites[0]++;
                return widened;
            }
        }

        // Simplify explicit Widen and Convert nodes (BIP039-D4)
        if (cur instanceof HirExpr.Widen w) {
            HirExpr folded = HirConstFolder.tryFoldWiden(w);
            if (folded != null) {
                rewrites[0]++;
                return folded;
            }
        }
        if (cur instanceof HirExpr.Convert cv) {
            HirExpr folded = HirConstFolder.tryFoldConvert(cv);
            if (folded != null) {
                rewrites[0]++;
                return folded;
            }
        }
        if (cur instanceof HirExpr.ProvenConvert pv) {
            HirExpr folded = HirConstFolder.tryFoldProvenConvert(pv);
            if (folded != null) {
                rewrites[0]++;
                return folded;
            }
        }

        // Short-circuit logic folding
        if (cur instanceof HirExpr.Logic l) {
            HirExpr folded = HirConstFolder.tryFoldLogic(l);
            if (folded != null) {
                rewrites[0]++;
                return folded;
            }
        }

        // Whitelisted pure deterministic JDK calls (Math.*, String.*, Range deforestation)
        if (cur instanceof HirExpr.JavaMethodCall jm) {
            HirExpr folded = HirConstFolder.tryFoldJavaCall(jm, module);
            if (folded != null) {
                rewrites[0]++;
                return folded;
            }
        }
        if (cur instanceof HirExpr.CoreMethodCall cm) {
            HirExpr folded = HirConstFolder.tryFoldCoreMethodCall(cm, module);
            if (folded != null) {
                rewrites[0]++;
                return folded;
            }
        }

        if (cur instanceof HirExpr.EnumOp eo) {
            HirExpr folded = HirEnumOpt.tryFoldEnumOp(eo, module);
            if (folded != null) {
                rewrites[0]++;
                return folded;
            }
        }

        // Direct constant folding for Unary / Binary (including wideningRank >= 0 & non-BOOL NOT)
        if (cur instanceof HirExpr.Unary u) {
            HirExpr folded = HirConstFolder.tryFoldUnary(u);
            if (folded != null) {
                rewrites[0]++;
                return folded;
            }
        }
        if (cur instanceof HirExpr.Binary b) {
            HirExpr folded = HirConstFolder.tryFoldBinary(b, module);
            if (folded != null) {
                rewrites[0]++;
                return folded;
            }
        }

        // Expression-local AeGraph algebraic, bitwise, and non-dropping simplification (BIP057-D2)
        HirExpr simplified = HirENodeSupport.trySimplifyExpressionLocal(cur, module, verify);
        if (simplified != null && simplified != cur) {
            rewrites[0]++;
            return simplified;
        }

        return cur;
    }

    // ---------------------------------------------------------------- match folding & guard
    // pruning (BIP038-I5)

    private HirExpr simplifyMatch(
            HirExpr.Match m,
            Map<Integer, HirExpr> env,
            Set<Integer> assigned,
            ModuleConstFolder.LocalConstScope localConstDefs,
            HirModule module,
            int optLevel,
            boolean verify,
            int[] rewrites) {
        HirExpr ns =
                simplifyExpr(
                        m.scrutinee(),
                        env,
                        assigned,
                        localConstDefs,
                        module,
                        optLevel,
                        verify,
                        rewrites);
        boolean changed = ns != m.scrutinee();
        List<HirExpr.MatchArm> narms = new ArrayList<>(m.arms().size());
        for (HirExpr.MatchArm arm : m.arms()) {
            HirPattern np =
                    HirRewriter.rewritePattern(
                            arm.pattern(),
                            child ->
                                    simplifyExpr(
                                            child,
                                            env,
                                            assigned,
                                            localConstDefs,
                                            module,
                                            optLevel,
                                            verify,
                                            rewrites));
            Map<Integer, HirExpr> armEnv = new HashMap<>(env);
            for (HirVar bv : arm.boundVars()) {
                armEnv.remove(bv.id());
            }
            HirExpr ng =
                    arm.guard() != null
                            ? simplifyExpr(
                                    arm.guard(),
                                    armEnv,
                                    assigned,
                                    localConstDefs,
                                    module,
                                    optLevel,
                                    verify,
                                    rewrites)
                            : null;
            if (ng != null) {
                HirExpr unwrappedG = HirRewriter.unwrapTransparent(ng);
                if (unwrappedG instanceof HirExpr.Const gc) {
                    if (Truth.test(gc.value())) {
                        ng = null;
                        changed = true;
                        rewrites[0]++;
                    } else if (HirPurity.isPatternPureNothrowTerminating(np, module)) {
                        changed = true;
                        rewrites[0]++;
                        continue;
                    }
                }
            }
            HirExpr nb =
                    simplifyExpr(
                            arm.body(),
                            new HashMap<>(armEnv),
                            assigned,
                            localConstDefs,
                            module,
                            optLevel,
                            verify,
                            rewrites);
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
            Map<Integer, HirExpr> elseEnv = new HashMap<>(env);
            if (ne.var() != null) {
                elseEnv.remove(ne.var().id());
            }
            HirExpr neb =
                    simplifyExpr(
                            ne.body(),
                            elseEnv,
                            assigned,
                            localConstDefs,
                            module,
                            optLevel,
                            verify,
                            rewrites);
            if (neb != ne.body()) {
                changed = true;
                ne = new HirExpr.MatchElse(ne.var(), neb, ne.bodyWideningRank(), ne.line());
            }
        }
        HirExpr.Match rebuilt =
                changed
                        ? new HirExpr.Match(
                                ns, m.scrutineeVar(), narms, ne, m.exhaustive(), m.meta())
                        : m;

        // Constant-scrutinee folding
        HirExpr unwrappedScrut = HirRewriter.unwrapTransparent(rebuilt.scrutinee());
        if (unwrappedScrut instanceof HirExpr.Const sc && rebuilt.meta().checkedType() == null) {
            HirExpr folded = HirConstFolder.tryFoldConstMatch(sc, rebuilt, module);
            if (folded != null) {
                rewrites[0]++;
                return folded;
            }
        }
        if (unwrappedScrut instanceof HirExpr.EnumConstRef ecr
                && rebuilt.meta().checkedType() == null) {
            HirExpr folded = HirEnumOpt.tryFoldEnumMatch(ecr, rebuilt, module);
            if (folded != null) {
                rewrites[0]++;
                return folded;
            }
        }
        return rebuilt;
    }

    private static void collectAssignedVars(HirExpr expr, Set<Integer> out) {
        if (expr == null) return;
        if (expr instanceof HirExpr.VarAssign a) {
            out.add(a.var().id());
        }
        HirRewriter.rewriteChildren(
                expr,
                child -> {
                    collectAssignedVars(child, out);
                    return child;
                });
    }
}
