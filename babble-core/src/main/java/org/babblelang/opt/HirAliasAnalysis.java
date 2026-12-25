package org.babblelang.opt;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.ir.hir.IrEffect;

/**
 * Per-function {@code unique}-parameter escape and alias-partition analysis backing {@link
 * HirEffectAnalysis} ({@code BIP039-D2}, {@code BIP091-D3}).
 */
final class HirAliasAnalysis {
    private HirAliasAnalysis() {}

    /** Computes immutable per-variable alias partitions for {@code fn}. */
    public static Map<Integer, IrEffect.AliasClass> computeVarAliases(HirFunction fn) {
        if (fn == null) {
            return Map.of();
        }
        Set<Integer> reassigned = new HashSet<>();
        for (HirExpr s : fn.body()) {
            collectAssignedVars(s, reassigned);
        }
        Map<Integer, IrEffect.AliasClass> aliases = new HashMap<>();
        List<HirParam> params = fn.params();
        for (int i = 0; i < params.size(); i++) {
            HirParam p = params.get(i);
            HirVar v = p.var();
            if (v == null || v.primitiveKind().isPrimitive()) {
                continue;
            }
            if (p.isUnique() && !reassigned.contains(v.id()) && !v.cell()) {
                aliases.put(v.id(), IrEffect.AliasClass.uniqueParam(i));
            }
        }
        for (HirExpr s : fn.body()) {
            propagateAliases(s, reassigned, aliases);
        }
        if (!aliases.isEmpty()) {
            Set<Integer> escapedUnique = new HashSet<>();
            for (HirExpr s : fn.body()) {
                collectEscapedUniqueParams(s, aliases, escapedUnique);
            }
            if (!escapedUnique.isEmpty()) {
                aliases.entrySet()
                        .removeIf(e ->
                                e.getValue() instanceof IrEffect.AliasClass.UniqueParam u
                                        && escapedUnique.contains(u.paramIndex()));
            }
        }
        return Map.copyOf(aliases);
    }

    private static void collectAssignedVars(HirExpr expr, Set<Integer> out) {
        if (expr == null) {
            return;
        }
        if (expr instanceof HirExpr.VarAssign a) {
            out.add(a.var().id());
        }
        expr.forEachChild(child -> collectAssignedVars(child, out));
    }

    private static void propagateAliases(
            HirExpr expr, Set<Integer> reassigned, Map<Integer, IrEffect.AliasClass> aliases) {
        if (expr == null) {
            return;
        }
        if (expr instanceof HirExpr.Def d
                && d.var() != null
                && d.value() != null
                && !d.var().cell()
                && !reassigned.contains(d.var().id())) {
            IrEffect.AliasClass rhsAlias = staticAliasOf(d.value(), aliases);
            if (rhsAlias != IrEffect.AliasClass.SHARED) {
                aliases.put(d.var().id(), rhsAlias);
            }
        }
        expr.forEachChild(child -> propagateAliases(child, reassigned, aliases));
    }

    private static void collectEscapedUniqueParams(
            HirExpr expr, Map<Integer, IrEffect.AliasClass> aliases, Set<Integer> escaped) {
        if (expr == null) {
            return;
        }
        switch (expr) {
            case HirExpr.VarRead vr -> {
                if (aliases.get(vr.var().id()) instanceof IrEffect.AliasClass.UniqueParam u) {
                    escaped.add(u.paramIndex());
                }
            }
            case HirExpr.FieldGet g
                    when g.target() instanceof org.babblelang.ir.hir.HirFieldTarget.ThisField
                            || g.target()
                                    instanceof org.babblelang.ir.hir.HirFieldTarget.JavaField ->
                    visitNonEscaping(g.receiver(), aliases, escaped);
            case HirExpr.FieldSet s
                    when s.target() instanceof org.babblelang.ir.hir.HirFieldTarget.ThisField
                            || s.target()
                                    instanceof org.babblelang.ir.hir.HirFieldTarget.JavaField -> {
                visitNonEscaping(s.receiver(), aliases, escaped);
                collectEscapedUniqueParams(s.value(), aliases, escaped);
            }
            case HirExpr.Intrinsic in -> {
                switch (in.op()) {
                    case org.babblelang.ir.hir.HirIntrinsic.ArrayOp op -> {
                        visitNonEscaping(in.receiver(), aliases, escaped);
                        for (int i = 0; i < in.args().size(); i++) {
                            if (op.kind() == LoweringTargets.ArrayOpKind.COPY
                                    && i == 1
                                    && op.elemKind().isPrimitive()) {
                                visitNonEscaping(in.args().get(1), aliases, escaped);
                            } else {
                                collectEscapedUniqueParams(in.args().get(i), aliases, escaped);
                            }
                        }
                    }
                    case org.babblelang.ir.hir.HirIntrinsic.SliceOp op -> {
                        // Creating a slice borrows the backing array; slice methods do not escape
                        // backing unless returning a slice or storing into a ref slice.
                        if (op.kind() == LoweringTargets.SliceOpKind.SET
                                && !op.elemKind().isPrimitive()) {
                            visitNonEscaping(in.receiver(), aliases, escaped);
                            for (HirExpr a : in.args()) {
                                collectEscapedUniqueParams(a, aliases, escaped);
                            }
                        } else {
                            visitNonEscaping(in.receiver(), aliases, escaped);
                            for (HirExpr a : in.args()) {
                                visitNonEscaping(a, aliases, escaped);
                            }
                        }
                    }
                    default ->
                            in.forEachChild(c -> collectEscapedUniqueParams(c, aliases, escaped));
                }
            }
            case HirExpr.Def d -> {
                if (d.var() != null && aliases.containsKey(d.var().id())) {
                    visitNonEscaping(d.value(), aliases, escaped);
                } else {
                    collectEscapedUniqueParams(d.value(), aliases, escaped);
                }
            }
            case HirExpr.Binary b -> {
                if (b.op() == HirExpr.BinaryOp.EQ || b.op() == HirExpr.BinaryOp.NEQ) {
                    visitNonEscaping(b.left(), aliases, escaped);
                    visitNonEscaping(b.right(), aliases, escaped);
                } else {
                    collectEscapedUniqueParams(b.left(), aliases, escaped);
                    collectEscapedUniqueParams(b.right(), aliases, escaped);
                }
            }
            case HirExpr.Is is -> visitNonEscaping(is.left(), aliases, escaped);
            case HirExpr.Call c -> {
                boolean noEscape = isNonEscapingCall(c.meta());
                switch (c.target()) {
                    case HirCallTarget.DirectBabble _, HirCallTarget.DirectStaticMethod _ -> {
                        collectEscapedUniqueParams(c.receiver(), aliases, escaped);
                        visitCallArgsEscape(c.args(), noEscape, aliases, escaped);
                    }
                    case HirCallTarget.DirectThisMethod _,
                            HirCallTarget.JavaMethod _,
                            HirCallTarget.Interface _,
                            HirCallTarget.CoreMethod _ -> {
                        if (noEscape) {
                            visitNonEscaping(c.receiver(), aliases, escaped);
                        } else {
                            collectEscapedUniqueParams(c.receiver(), aliases, escaped);
                        }
                        visitCallArgsEscape(c.args(), noEscape, aliases, escaped);
                    }
                    default ->
                            c.forEachChild(
                                    child -> collectEscapedUniqueParams(child, aliases, escaped));
                }
            }
            default ->
                    expr.forEachChild(child -> collectEscapedUniqueParams(child, aliases, escaped));
        }
    }

    private static void visitCallArgsEscape(
            List<HirCallArg> args,
            boolean noEscape,
            Map<Integer, IrEffect.AliasClass> aliases,
            Set<Integer> escaped) {
        for (HirCallArg arg : args) {
            if (noEscape) {
                visitNonEscaping(arg.value(), aliases, escaped);
            } else {
                collectEscapedUniqueParams(arg.value(), aliases, escaped);
            }
        }
    }

    private static void visitNonEscaping(
            HirExpr expr, Map<Integer, IrEffect.AliasClass> aliases, Set<Integer> escaped) {
        if (expr == null) {
            return;
        }
        HirExpr cur = unwrapAliasForwarding(expr);
        if (cur instanceof HirExpr.VarRead) {
            return;
        }
        collectEscapedUniqueParams(cur, aliases, escaped);
    }

    private static boolean isNonEscapingCall(ExprMeta meta) {
        return meta.effects().isHermetic()
                && (meta.kind().isPrimitive() || meta.deeplyImmutable() || meta.frozen());
    }

    static IrEffect.AliasClass staticAliasOf(
            HirExpr expr, Map<Integer, IrEffect.AliasClass> aliases) {
        if (expr == null) {
            return IrEffect.AliasClass.SHARED;
        }
        ExprMeta meta = expr.meta();
        if (meta.frozen() || meta.deeplyImmutable()) {
            return IrEffect.AliasClass.FROZEN;
        }
        HirExpr cur = unwrapAliasForwarding(expr);
        if (cur instanceof HirExpr.Annotation a
                && a.op() instanceof org.babblelang.ir.hir.AnnotationOp.Freeze) {
            return IrEffect.AliasClass.FROZEN;
        }
        if (cur instanceof HirExpr.VarRead vr) {
            return aliases.getOrDefault(vr.var().id(), IrEffect.AliasClass.SHARED);
        }
        return IrEffect.AliasClass.SHARED;
    }

    private static HirExpr unwrapAliasForwarding(HirExpr expr) {
        while (true) {
            if (expr instanceof HirExpr.Block b && b.isTransparentSingleExpr()) {
                expr = b.statements().get(0);
            } else if (expr instanceof HirExpr.Annotation a
                    && (a.op() instanceof org.babblelang.ir.hir.AnnotationOp.Narrow
                            || a.op() instanceof org.babblelang.ir.hir.AnnotationOp.Move)) {
                expr = a.operand();
            } else if (expr instanceof HirExpr.Coerce c
                    && c.op() instanceof org.babblelang.ir.hir.CoerceOp.Convert cv
                    && cv.targetKind() == PrimitiveKind.NONE
                    && c.operand().meta().kind() == PrimitiveKind.NONE) {
                expr = c.operand();
            } else {
                return expr;
            }
        }
    }
}
