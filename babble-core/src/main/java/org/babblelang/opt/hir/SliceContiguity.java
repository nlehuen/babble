package org.babblelang.opt.hir;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.SeqCallPlan.OpKind;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirIntrinsic;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.HirRewriter;

/**
 * Which slices have their elements side by side, as far as their definitions say ({@code
 * BIP108-D12}). {@link HirConstClonePass} uses this to clone a function that asks {@code
 * isContiguous()} about a parameter.
 */
final class SliceContiguity {
    /** Any local, for {@link #asks}. */
    private static final int ANY = -1;

    private SliceContiguity() {}

    /** The locals of {@code module} that always hold a contiguous slice. */
    static Set<Integer> locals(HirModule module) {
        Map<Integer, HirExpr> defs = new HashMap<>();
        Set<Integer> assigned = new HashSet<>();
        module.topLevelStatements().forEach(s -> collect(s, defs, assigned));
        for (HirFunction fn : module.functions().values()) {
            fn.body().forEach(s -> collect(s, defs, assigned));
        }
        Set<Integer> out = new HashSet<>();
        defs.forEach((id, value) -> {
            if (!assigned.contains(id) && isContiguous(value, Set.of())) {
                out.add(id);
            }
        });
        return out;
    }

    /** Replaces each question whose answer the definitions give already. */
    static HirModule fold(HirModule module, int[] rewrites) {
        boolean asks = false;
        for (HirFunction fn : module.functions().values()) {
            asks |= fn.body().stream().anyMatch(s -> asks(s, ANY));
        }
        Set<Integer> known = asks ? locals(module) : Set.of();
        if (known.isEmpty()) {
            return module;
        }
        Map<Integer, HirFunction> functions = new LinkedHashMap<>(module.functions());
        for (Map.Entry<Integer, HirFunction> e : module.functions().entrySet()) {
            List<HirExpr> body =
                    HirRewriter.rewriteList(e.getValue().body(), s -> assume(s, known));
            if (body != e.getValue().body()) {
                functions.put(e.getKey(), e.getValue().withBody(body));
                rewrites[0]++;
            }
        }
        return module.withUpdates(
                module.topLevelStatements(),
                functions,
                module.classes(),
                module.interfaces(),
                module.nextVarId(),
                module.nextOwnerId());
    }

    private static void collect(HirExpr expr, Map<Integer, HirExpr> defs, Set<Integer> assigned) {
        if (expr == null) {
            return;
        }
        if (expr instanceof HirExpr.VarAssign a && a.var() != null) {
            assigned.add(a.var().id());
        } else if (expr instanceof HirExpr.Def d
                && d.var() != null
                && d.value() != null
                && defs.putIfAbsent(d.var().id(), d.value()) != null) {
            assigned.add(d.var().id());
        }
        expr.forEachChild(c -> collect(c, defs, assigned));
    }

    /** Whether {@code expr} gives a contiguous slice each time it is evaluated. */
    static boolean isContiguous(HirExpr expr, Set<Integer> locals) {
        HirExpr e = HirRewriter.unwrapTransparent(RecordLayout.unwrapOwnership(expr));
        if (e instanceof HirExpr.VarRead vr) {
            return locals.contains(vr.var().id());
        }
        if (!(e instanceof HirExpr.Intrinsic in)) {
            return false;
        }
        if (in.op() instanceof HirIntrinsic.SliceOp op) {
            return switch (op.kind()) {
                case OF_ARRAY, OF_RANGE -> true;
                default -> false;
            };
        }
        if (!(in.op() instanceof HirIntrinsic.NdSeqOp op)
                || op.plan() == null
                || !(in.receiver() instanceof HirExpr.VarRead source)
                || !isArray(source.var())) {
            return false;
        }
        return switch (op.plan().kind()) {
            case VIEW_AS_SLICE, VIEW_AS_SLICE_MUT -> true;
            case VIEW_SLICE, VIEW_SLICE_MUT -> isLeadingBlock(op.callArgs(in.args()));
            default -> false;
        };
    }

    private static boolean isArray(HirVar v) {
        String ref = v.refInternalName();
        return ref != null
                && (ref.startsWith("[") || ref.equals("org/babblelang/runtime/jvm/NdArray"));
    }

    /** Indices, then at most one plain range, then whole axes: one run of a row-major array. */
    private static boolean isLeadingBlock(List<HirExpr> selectors) {
        int k = 0;
        while (k < selectors.size() && selectors.get(k).meta().kind() == PrimitiveKind.INT) {
            k++;
        }
        if (k < selectors.size()
                && selectors.get(k) instanceof HirExpr.Intrinsic in
                && in.op() instanceof HirIntrinsic.Range) {
            k++;
        }
        while (k < selectors.size()) {
            if (!(selectors.get(k) instanceof HirExpr.Const c) || c.value() != null) {
                return false;
            }
            k++;
        }
        return true;
    }

    /** The local that {@code expr} asks {@code isContiguous()} about, or null. */
    static HirVar asked(HirExpr expr) {
        return expr instanceof HirExpr.Intrinsic in
                        && in.op() instanceof HirIntrinsic.NdSeqOp op
                        && op.plan() != null
                        && op.plan().kind() == OpKind.META_IS_CONTIGUOUS
                        && in.receiver() instanceof HirExpr.VarRead vr
                ? vr.var()
                : null;
    }

    static boolean asks(List<HirExpr> stmts, int varId) {
        for (HirExpr s : stmts) {
            if (asks(s, varId)) {
                return true;
            }
        }
        return false;
    }

    private static boolean asks(HirExpr expr, int varId) {
        HirVar v = asked(expr);
        if (v != null && (varId == ANY || v.id() == varId)) {
            return true;
        }
        boolean[] found = {false};
        expr.forEachChild(c -> found[0] = found[0] || (c != null && asks(c, varId)));
        return found[0];
    }

    /** Replaces {@code v.isContiguous()} with {@code true} for each local in {@code ids}. */
    static HirExpr assume(HirExpr expr, Set<Integer> ids) {
        if (expr == null || ids.isEmpty() || expr instanceof HirExpr.Literally) {
            return expr;
        }
        HirVar v = asked(expr);
        if (v != null && ids.contains(v.id())) {
            return new HirExpr.Const(true, expr.meta());
        }
        return HirRewriter.rewriteChildren(expr, c -> assume(c, ids));
    }
}
