package org.babblelang.opt.hir;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirMatchers;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.ir.hir.IrEffect;
import org.babblelang.opt.HirEffectAnalysis;
import org.babblelang.opt.HirRewriter;

/**
 * Soundness-analysis and AST-inspection helpers for {@link HirPipelineLifter} ({@code BIP042-I3},
 * {@code BIP042-D5}).
 */
final class HirPipelineAnalysis {
    private HirPipelineAnalysis() {}

    static boolean areProducersDisjointFromConsumer(
            HirModule module,
            HirEffectAnalysis fx,
            Map<Integer, HirVar> freshLocalLists,
            Map<Integer, HirVar> freshLocalSets,
            List<HirExpr.For> producers,
            List<HirVar> tempVars,
            HirExpr.For consumer) {
        Set<Integer> tempIds = new HashSet<>();
        for (HirVar tv : tempVars) {
            tempIds.add(tv.id());
        }
        Set<Integer> consumerWrittenVars = collectModifiedVars(consumer.body());
        boolean consumerWritesName = containsNameAssign(consumer.body());

        Set<Integer> producerReadVars = new HashSet<>();
        boolean producerReadsMutableName = false;
        Set<IrEffect.AliasClass> producerHeapReads = new HashSet<>();

        for (int i = 0; i < producers.size(); i++) {
            HirExpr.For pf = producers.get(i);
            collectReadVars(pf, producerReadVars);
            if (containsMutableNameRead(pf)) {
                producerReadsMutableName = true;
            }
            if (i == 0 && pf.countedRange() == null && pf.iterable() != null) {
                producerHeapReads.add(fx.aliasOf(pf.iterable()));
            }
            for (HirExpr s : pf.body()) {
                scanProducerHeapReads(module, fx, s, tempIds, producerHeapReads);
            }
        }
        for (int w : consumerWrittenVars) {
            if (producerReadVars.contains(w)) {
                return false;
            }
        }
        if (consumerWritesName && producerReadsMutableName) {
            return false;
        }
        if (producerHeapReads.isEmpty()) {
            return true;
        }
        boolean[] conflict = {false};
        for (HirExpr s : consumer.body()) {
            scanConsumerWrites(
                    fx,
                    freshLocalLists,
                    freshLocalSets,
                    s,
                    producerHeapReads,
                    producerReadVars,
                    conflict);
            if (conflict[0]) {
                return false;
            }
        }
        return true;
    }

    static boolean isCollectionAddOn(HirExpr expr, Predicate<Integer> receiverVarMatches) {
        HirExpr.Call c = HirMatchers.asJavaMethod(expr);
        if (c == null) {
            return false;
        }
        HirCallTarget.JavaMethod jm = HirMatchers.javaMethod(c);
        return !jm.target().isStatic()
                && "add".equals(jm.target().method().getName())
                && c.args().size() == 1
                && HirRewriter.unwrapTransparent(c.receiver()) instanceof HirExpr.VarRead vr
                && receiverVarMatches.test(vr.var().id());
    }

    /**
     * Whether {@code expr} is pure, deterministic and terminating. Unlike {@link
     * HirEffectAnalysis#effectOf}, accepts a {@code throw} whose exception is one ({@link
     * #isReorderableThrow}).
     */
    static boolean isReorderable(HirEffectAnalysis fx, HirExpr expr) {
        if (expr instanceof HirExpr.Throw t) {
            return isReorderableThrow(fx, t);
        }
        if (!anyStmt(List.of(expr), HirExpr.Throw.class::isInstance)) {
            return fx.effectOf(expr).isReorderable();
        }
        if (expr instanceof HirExpr.Try || !fx.shallowEffectOf(expr).isReorderable()) {
            return false;
        }
        boolean[] ok = {true};
        expr.forEachChild(child -> ok[0] = ok[0] && isReorderable(fx, child));
        return ok[0];
    }

    /**
     * Whether {@code t} throws a new exception that is pure, deterministic and terminating to
     * build. For a Babble record or class, the effect checker decides. The constructor of a Java
     * exception is assumed to terminate.
     */
    static boolean isReorderableThrow(HirEffectAnalysis fx, HirExpr.Throw t) {
        return isReorderableException(fx, t.value());
    }

    private static boolean isReorderableException(HirEffectAnalysis fx, HirExpr raw) {
        HirExpr value = HirRewriter.unwrapTransparent(raw);
        EffectSet effects = value.meta().effects();
        if (effects == null || !effects.isPure() || !effects.isDeterministic()) {
            return false;
        }
        if (value instanceof HirExpr.DirectNew n) {
            return effects.terminating()
                    && n.args().stream().allMatch(arg -> isReorderable(fx, arg));
        }
        return value instanceof HirExpr.Call c
                && c.target() instanceof HirCallTarget.JavaConstructor ctor
                && Throwable.class.isAssignableFrom(ctor.target().constructor().getDeclaringClass())
                && c.argExprs().stream()
                        .allMatch(arg ->
                                isPlainText(fx, arg)
                                        || isReorderable(fx, arg)
                                        || isReorderableException(fx, arg));
    }

    /** A string, a scalar, or a concatenation of them: turning it into text calls no user code. */
    private static boolean isPlainText(HirEffectAnalysis fx, HirExpr expr) {
        if (HirRewriter.unwrapTransparent(expr) instanceof HirExpr.Binary b
                && b.op() == HirExpr.BinaryOp.ADD
                && !b.meta().kind().isPrimitive()) {
            return isPlainText(fx, b.left()) && isPlainText(fx, b.right());
        }
        return (expr.meta().stringType() || expr.meta().kind().isPrimitive())
                && isReorderable(fx, expr);
    }

    /**
     * Whether evaluating {@code expr} writes nothing but {@code locals} (extended with the locals
     * it declares) and {@code add}s to {@code collections}, and is deterministic, terminating and
     * free of jumps. It may throw.
     */
    static boolean updatesOnly(
            HirEffectAnalysis fx, HirExpr expr, Set<Integer> locals, Set<Integer> collections) {
        if (isCollectionAddOn(expr, collections::contains)) {
            return updatesOnly(fx, ((HirExpr.Call) expr).argExpr(0), locals, collections);
        }
        if (expr instanceof HirExpr.Throw t) {
            return isReorderableThrow(fx, t);
        }
        boolean allowed;
        if (expr instanceof HirExpr.Def d) {
            allowed = d.var() != null && !d.var().cell() && !d.var().isCaptured();
            if (allowed) {
                locals.add(d.var().id());
            }
        } else if (expr instanceof HirExpr.VarAssign va) {
            allowed =
                    locals.contains(va.var().id())
                            && (va.operator() == null || va.var().primitiveKind().isPrimitive());
        } else if (expr instanceof HirExpr.For f) {
            allowed = f.countedRange() != null;
        } else {
            IrEffect eff = fx.shallowEffectOf(expr);
            allowed =
                    (eff.kind() == IrEffect.Kind.PURE || eff.kind() == IrEffect.Kind.READ)
                            && eff.terminates()
                            && eff.deterministic();
        }
        boolean[] ok = {allowed};
        expr.forEachChild(child -> {
            if (ok[0] && !updatesOnly(fx, child, locals, collections)) {
                ok[0] = false;
            }
        });
        return ok[0];
    }

    private static void scanConsumerWrites(
            HirEffectAnalysis fx,
            Map<Integer, HirVar> freshLocalLists,
            Map<Integer, HirVar> freshLocalSets,
            HirExpr expr,
            Set<IrEffect.AliasClass> producerReads,
            Set<Integer> producerReadVars,
            boolean[] conflict) {
        if (conflict[0]) {
            return;
        }
        if (expr instanceof HirExpr.Throw t && isReorderableThrow(fx, t)) {
            return;
        }
        if (isCollectionAddOn(
                expr,
                id ->
                        (freshLocalLists.containsKey(id) || freshLocalSets.containsKey(id))
                                && !producerReadVars.contains(id))) {
            HirExpr.Call c = (HirExpr.Call) expr;
            scanConsumerWrites(
                    fx,
                    freshLocalLists,
                    freshLocalSets,
                    c.argExpr(0),
                    producerReads,
                    producerReadVars,
                    conflict);
            return;
        }
        if (expr instanceof HirExpr.VarAssign va
                && !va.var().cell()
                && (va.operator() == null || va.var().primitiveKind().isPrimitive())) {
            scanConsumerWrites(
                    fx,
                    freshLocalLists,
                    freshLocalSets,
                    va.value(),
                    producerReads,
                    producerReadVars,
                    conflict);
            return;
        }
        IrEffect eff = fx.shallowEffectOf(expr);
        if (eff.kind() == IrEffect.Kind.IMPURE || eff.kind() == IrEffect.Kind.WRITE) {
            for (IrEffect.AliasClass readAlias : producerReads) {
                if (IrEffect.AliasClass.overlapsWrite(readAlias, eff.alias())) {
                    conflict[0] = true;
                    return;
                }
            }
        }
        expr.forEachChild(child -> {
            scanConsumerWrites(
                    fx,
                    freshLocalLists,
                    freshLocalSets,
                    child,
                    producerReads,
                    producerReadVars,
                    conflict);
        });
    }

    private static void scanProducerHeapReads(
            HirModule module,
            HirEffectAnalysis fx,
            HirExpr expr,
            Set<Integer> tempIds,
            Set<IrEffect.AliasClass> out) {
        if (isCollectionAddOn(expr, tempIds::contains)) {
            scanProducerHeapReads(module, fx, ((HirExpr.Call) expr).argExpr(0), tempIds, out);
            return;
        }
        if (expr instanceof HirExpr.Throw t && isReorderableThrow(fx, t)) {
            return;
        }
        HirExpr.Call dbCall = HirMatchers.asDirectBabble(expr);
        if (dbCall != null && HirEffectAnalysis.isPureNothrowTerminating(dbCall, module)) {
            for (HirExpr arg : dbCall.argExprs()) {
                scanProducerHeapReads(module, fx, arg, tempIds, out);
            }
            return;
        }
        IrEffect eff = fx.shallowEffectOf(expr);
        if (eff.kind() == IrEffect.Kind.READ) {
            if (eff.alias() != IrEffect.AliasClass.FROZEN) {
                out.add(eff.alias());
            }
        } else if (eff.kind() == IrEffect.Kind.WRITE || eff.kind() == IrEffect.Kind.IMPURE) {
            out.add(IrEffect.AliasClass.SHARED);
        }
        expr.forEachChild(child -> scanProducerHeapReads(module, fx, child, tempIds, out));
    }

    static boolean iteratesVar(HirExpr.For f, HirVar var) {
        return f.countedRange() == null
                && f.iterable() != null
                && HirRewriter.unwrapTransparent(f.iterable()) instanceof HirExpr.VarRead vr
                && vr.var().id() == var.id();
    }

    static boolean isUnitStep(HirExpr step) {
        if (step == null) {
            return true;
        }
        HirExpr u = HirRewriter.unwrapTransparent(step);
        return u instanceof HirExpr.Const c && c.value() instanceof Number n && n.longValue() == 1L;
    }

    static boolean isVarReflexiveEq(HirVar v, HirExpr.For f) {
        return v.primitiveKind().isPrimitive();
    }

    static HirExpr unwrapStmtConvert(HirExpr expr) {
        HirExpr cur = HirRewriter.unwrapTransparent(expr);
        HirExpr.Coerce c;
        while ((c = HirMatchers.asConvert(cur)) != null
                && HirMatchers.convert(c).targetKind() == PrimitiveKind.NONE) {
            cur = HirRewriter.unwrapTransparent(c.operand());
        }
        return cur;
    }

    static HirExpr unwrapBoxConvert(HirExpr expr) {
        HirExpr cur = HirRewriter.unwrapTransparent(expr);
        HirExpr.Coerce c = HirMatchers.asConvert(cur);
        if (c != null
                && HirMatchers.convert(c).targetKind() == PrimitiveKind.NONE
                && c.operand().meta().kind().isPrimitive()
                && c.meta().checkedType() == null) {
            return HirRewriter.unwrapTransparent(c.operand());
        }
        return cur;
    }

    static HirExpr extractListAddArg(HirExpr stmt, HirVar tmpVar) {
        if (!isCollectionAddOn(stmt, id -> id == tmpVar.id())) {
            return null;
        }
        HirExpr.Call c = (HirExpr.Call) stmt;
        return c.meta().checkedType() == null ? c.argExpr(0) : null;
    }

    private static final Set<Class<?>> JUMP_TYPES =
            Set.of(HirExpr.Break.class, HirExpr.Continue.class, HirExpr.Return.class);

    private static final Set<Class<?>> DECL_OR_CONTROL_FLOW_TYPES =
            Set.of(
                    HirExpr.Def.class,
                    HirExpr.Break.class,
                    HirExpr.Continue.class,
                    HirExpr.Return.class,
                    HirExpr.Throw.class,
                    HirExpr.For.class,
                    HirExpr.While.class);

    static void walkExpr(HirExpr expr, Consumer<HirExpr> visitor) {
        visitor.accept(expr);
        expr.forEachChild(child -> walkExpr(child, visitor));
    }

    static int countVarRefsInBody(List<HirExpr> stmts, int varId) {
        int total = 0;
        for (HirExpr s : stmts) {
            total += countVarRefs(s, varId);
        }
        return total;
    }

    static int countVarRefs(HirExpr expr, int varId) {
        int[] count = {0};
        walkExpr(
                expr,
                e -> {
                    if ((e instanceof HirExpr.VarRead vr && vr.var().id() == varId)
                            || (e instanceof HirExpr.VarAssign va && va.var().id() == varId)) {
                        count[0]++;
                    }
                });
        return count[0];
    }

    static Set<Integer> collectModifiedVars(List<HirExpr> stmts) {
        Set<Integer> out = new HashSet<>();
        for (HirExpr s : stmts) {
            walkExpr(
                    s,
                    e -> {
                        if (e instanceof HirExpr.VarAssign va) {
                            out.add(va.var().id());
                        }
                    });
        }
        return out;
    }

    /**
     * Collects the locals assigned in the body of any {@link HirExpr.For} in {@code stmts}
     * (including nested loops): the values a lifted pipeline must not treat as loop-invariant.
     */
    static Set<Integer> collectLoopVariantVars(List<HirExpr> stmts) {
        Set<Integer> out = new HashSet<>();
        for (HirExpr s : stmts) {
            walkExpr(
                    s,
                    e -> {
                        if (e instanceof HirExpr.For f) {
                            out.addAll(collectModifiedVars(f.body()));
                        }
                    });
        }
        return out;
    }

    static void collectReadVars(HirExpr expr, Set<Integer> out) {
        walkExpr(
                expr,
                e -> {
                    if (e instanceof HirExpr.VarRead vr) {
                        out.add(vr.var().id());
                    }
                });
    }

    static void collectReferencedBinders(
            HirExpr expr, Map<Integer, String> varIdToBinder, Set<String> out) {
        walkExpr(
                expr,
                e -> {
                    if (e instanceof HirExpr.VarRead vr) {
                        String b = varIdToBinder.get(vr.var().id());
                        if (b != null) {
                            out.add(b);
                        }
                    }
                });
    }

    static boolean anyExpr(HirExpr expr, Predicate<HirExpr> predicate) {
        boolean[] found = {false};
        walkExpr(
                expr,
                e -> {
                    if (!found[0] && predicate.test(e)) {
                        found[0] = true;
                    }
                });
        return found[0];
    }

    private static boolean anyStmt(List<HirExpr> stmts, Predicate<HirExpr> predicate) {
        for (HirExpr s : stmts) {
            if (anyExpr(s, predicate)) {
                return true;
            }
        }
        return false;
    }

    /** Whether {@code stmts} may leave the loop other than by an exception. */
    static boolean containsJump(List<HirExpr> stmts) {
        return anyStmt(stmts, e -> JUMP_TYPES.contains(e.getClass()));
    }

    static boolean containsNarrowOrRightNarrowed(HirExpr expr) {
        return anyExpr(
                expr,
                e ->
                        (e instanceof HirExpr.Annotation a
                                        && a.op()
                                                instanceof
                                                org.babblelang.ir.hir.AnnotationOp.Narrow)
                                || (e instanceof HirExpr.Logic l && l.rightNarrowed()));
    }

    static boolean containsNameAssign(List<HirExpr> stmts) {
        return anyStmt(stmts, e -> e instanceof HirExpr.NameAssign);
    }

    static boolean containsMutableNameRead(HirExpr expr) {
        return anyExpr(expr, e -> e instanceof HirExpr.NameRead nr && !nr.finalBinding());
    }

    static boolean containsDeclOrControlFlow(HirExpr expr) {
        return anyExpr(
                expr,
                e ->
                        DECL_OR_CONTROL_FLOW_TYPES.contains(e.getClass())
                                || (e instanceof HirExpr.Block blk
                                        && !blk.declaredVars().isEmpty()));
    }

    static int hirNodeCount(HirExpr expr) {
        int[] count = {0};
        walkExpr(expr, e -> count[0]++);
        return count[0];
    }
}
